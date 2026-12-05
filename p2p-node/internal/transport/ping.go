package transport

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"sync"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/core/protocol"

	"github.com/peerforge/p2p-node/internal/identity"
)

const (
	// PingProtocolID is the libp2p stream protocol identifier for PeerForge signed ping/pong.
	PingProtocolID protocol.ID = "/peerforge/v1/ping/1.0.0"

	// PingProtocolVersion is the application message schema version.
	PingProtocolVersion uint16 = 1

	// pingSigningDomain provides domain separation so ping/pong signatures cannot be replayed in other protocols.
	pingSigningDomain = "peerforge:ping:v1"

	MsgTypePing uint8 = 1
	MsgTypePong uint8 = 2

	NonceSize    = 16
	MaxClockSkew = 5 * time.Minute
	ReplayWindow = 5 * time.Minute
)

var (
	ErrUnsupportedVersion = errors.New("unsupported ping protocol version")
	ErrUnexpectedMsgType  = errors.New("unexpected ping message type")
	ErrMalformedMessage   = errors.New("malformed ping message")
	ErrOversizedMessage   = errors.New("ping message exceeds maximum allowed size")
	ErrPeerMismatch       = errors.New("claimed sender peer ID does not match authenticated remote peer")
	ErrReplayDetected     = errors.New("replayed ping nonce detected")
	ErrStaleTimestamp     = errors.New("ping message timestamp outside allowed clock skew")
	ErrNonceMismatch      = errors.New("pong nonce does not match ping nonce")
)

// PingMessage is the wire representation exchanged over /peerforge/v1/ping/1.0.0.
type PingMessage struct {
	Type         uint8  `json:"type"`
	Version      uint16 `json:"version"`
	SenderPeerID string `json:"sender_peer_id"`
	Nonce        []byte `json:"nonce"`
	Timestamp    int64  `json:"timestamp"`
	Signature    []byte `json:"signature"`
}

// PingResult summarizes a verified ping/pong round trip.
type PingResult struct {
	RemotePeerID     peer.ID
	RTT              time.Duration
	SecurityProtocol string
}

// PingService handles incoming and outgoing signed ping/pong exchanges.
type PingService struct {
	h              host.Host
	id             *identity.Identity
	streamTimeout  time.Duration
	maxMessageSize int
	seenNonces     *nonceCache
}

// NewPingService constructs a PingService bound to h and id.
func NewPingService(h host.Host, id *identity.Identity, streamTimeout time.Duration, maxMessageSize int) *PingService {
	return &PingService{
		h:              h,
		id:             id,
		streamTimeout:  streamTimeout,
		maxMessageSize: maxMessageSize,
		seenNonces:     newNonceCache(ReplayWindow),
	}
}

// Register installs the PingProtocolID stream handler on the underlying libp2p host.
func (p *PingService) Register() {
	p.h.SetStreamHandler(PingProtocolID, p.handleStream)
}

// Ping opens a stream to target, sends a signed Ping, and verifies the signed Pong response.
func (p *PingService) Ping(ctx context.Context, target peer.ID) (*PingResult, error) {
	if target == "" {
		return nil, errors.New("target peer ID is empty")
	}

	nonce := make([]byte, NonceSize)
	if _, err := rand.Read(nonce); err != nil {
		return nil, fmt.Errorf("generate ping nonce: %w", err)
	}

	pingMsg, err := p.buildSignedMessage(MsgTypePing, nonce, time.Now().Unix())
	if err != nil {
		return nil, err
	}

	streamCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline {
		streamCtx, cancel = context.WithTimeout(ctx, p.streamTimeout)
		defer cancel()
	}

	start := time.Now()
	s, err := p.h.NewStream(network.WithAllowLimitedConn(streamCtx, "peerforge-ping"), target, PingProtocolID)
	if err != nil {
		return nil, fmt.Errorf("open ping stream to %s: %w", target, err)
	}
	defer func() {
		_ = s.Close()
	}()

	if err := s.SetDeadline(time.Now().Add(p.streamTimeout)); err != nil {
		_ = s.Reset()
		return nil, fmt.Errorf("set stream deadline: %w", err)
	}

	if err := writeFramedMessage(s, pingMsg, p.maxMessageSize); err != nil {
		_ = s.Reset()
		return nil, fmt.Errorf("write ping: %w", err)
	}
	if err := s.CloseWrite(); err != nil {
		_ = s.Reset()
		return nil, fmt.Errorf("close ping write side: %w", err)
	}

	pongMsg, err := readFramedMessage(s, p.maxMessageSize)
	if err != nil {
		_ = s.Reset()
		return nil, fmt.Errorf("read pong: %w", err)
	}

	if err := verifyStreamMessage(s, pongMsg, MsgTypePong, time.Now()); err != nil {
		_ = s.Reset()
		return nil, fmt.Errorf("verify pong: %w", err)
	}
	if !bytes.Equal(pongMsg.Nonce, nonce) {
		_ = s.Reset()
		return nil, ErrNonceMismatch
	}

	return &PingResult{
		RemotePeerID:     s.Conn().RemotePeer(),
		RTT:              time.Since(start),
		SecurityProtocol: string(s.Conn().ConnState().Security),
	}, nil
}

func (p *PingService) handleStream(s network.Stream) {
	defer func() {
		_ = s.Close()
	}()

	if err := s.SetDeadline(time.Now().Add(p.streamTimeout)); err != nil {
		_ = s.Reset()
		return
	}

	pingMsg, err := readFramedMessage(s, p.maxMessageSize)
	if err != nil {
		_ = s.Reset()
		return
	}

	now := time.Now()
	if err := verifyStreamMessage(s, pingMsg, MsgTypePing, now); err != nil {
		_ = s.Reset()
		return
	}

	if !p.seenNonces.MarkIfNew(s.Conn().RemotePeer(), pingMsg.Nonce, now) {
		_ = s.Reset()
		return
	}

	pongMsg, err := p.buildSignedMessage(MsgTypePong, pingMsg.Nonce, now.Unix())
	if err != nil {
		_ = s.Reset()
		return
	}

	if err := writeFramedMessage(s, pongMsg, p.maxMessageSize); err != nil {
		_ = s.Reset()
		return
	}
	_ = s.CloseWrite()
}

func (p *PingService) buildSignedMessage(msgType uint8, nonce []byte, timestamp int64) (PingMessage, error) {
	msg := PingMessage{
		Type:         msgType,
		Version:      PingProtocolVersion,
		SenderPeerID: p.id.PeerID().String(),
		Nonce:        append([]byte(nil), nonce...),
		Timestamp:    timestamp,
	}
	payload, err := signingPayload(msg)
	if err != nil {
		return PingMessage{}, err
	}
	sig, err := p.id.Sign(payload)
	if err != nil {
		return PingMessage{}, fmt.Errorf("sign ping message: %w", err)
	}
	msg.Signature = sig
	return msg, nil
}

// signingPayload constructs the deterministic, domain-separated byte sequence that is signed and verified.
// Format:
//
//	domain ("peerforge:ping:v1") || type (1B) || version (2B BE) ||
//	len(senderPeerID) (2B BE) || senderPeerID || len(nonce) (2B BE) || nonce || timestamp (8B BE)
func signingPayload(msg PingMessage) ([]byte, error) {
	if len(msg.SenderPeerID) > 0xFFFF {
		return nil, fmt.Errorf("%w: sender peer ID too long", ErrMalformedMessage)
	}
	if len(msg.Nonce) > 0xFFFF {
		return nil, fmt.Errorf("%w: nonce too long", ErrMalformedMessage)
	}

	totalLen := len(pingSigningDomain) + 1 + 2 + 2 + len(msg.SenderPeerID) + 2 + len(msg.Nonce) + 8
	buf := make([]byte, 0, totalLen)
	buf = append(buf, pingSigningDomain...)
	buf = append(buf, msg.Type)
	buf = binary.BigEndian.AppendUint16(buf, msg.Version)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.SenderPeerID)))
	buf = append(buf, msg.SenderPeerID...)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.Nonce)))
	buf = append(buf, msg.Nonce...)
	buf = binary.BigEndian.AppendUint64(buf, uint64(msg.Timestamp))
	return buf, nil
}

func verifyStreamMessage(s network.Stream, msg PingMessage, expectedType uint8, now time.Time) error {
	if msg.Version != PingProtocolVersion {
		return fmt.Errorf("%w: got %d, want %d", ErrUnsupportedVersion, msg.Version, PingProtocolVersion)
	}
	if msg.Type != expectedType {
		return fmt.Errorf("%w: got %d, want %d", ErrUnexpectedMsgType, msg.Type, expectedType)
	}
	if len(msg.Nonce) != NonceSize {
		return fmt.Errorf("%w: invalid nonce length %d", ErrMalformedMessage, len(msg.Nonce))
	}

	msgTime := time.Unix(msg.Timestamp, 0)
	skew := now.Sub(msgTime)
	if skew < 0 {
		skew = -skew
	}
	if skew > MaxClockSkew {
		return fmt.Errorf("%w: timestamp skew %v exceeds %v", ErrStaleTimestamp, skew, MaxClockSkew)
	}

	claimedID, err := peer.Decode(msg.SenderPeerID)
	if err != nil {
		return fmt.Errorf("%w: invalid sender peer ID: %v", ErrMalformedMessage, err)
	}

	remotePeer := s.Conn().RemotePeer()
	if claimedID != remotePeer {
		return fmt.Errorf("%w: claimed %s, authenticated %s", ErrPeerMismatch, claimedID, remotePeer)
	}

	remotePub := s.Conn().RemotePublicKey()
	if remotePub == nil {
		return fmt.Errorf("%w: missing remote public key on connection", identity.ErrInvalidSignature)
	}

	payload, err := signingPayload(msg)
	if err != nil {
		return err
	}

	return identity.VerifyWithPeerID(remotePeer, remotePub, payload, msg.Signature)
}

func writeFramedMessage(w io.Writer, msg PingMessage, maxSize int) error {
	data, err := json.Marshal(msg)
	if err != nil {
		return fmt.Errorf("marshal message: %w", err)
	}
	if len(data) == 0 || len(data) > maxSize {
		return fmt.Errorf("%w: %d bytes (max %d)", ErrOversizedMessage, len(data), maxSize)
	}

	var lenBuf [4]byte
	binary.BigEndian.PutUint32(lenBuf[:], uint32(len(data)))
	if _, err := w.Write(lenBuf[:]); err != nil {
		return err
	}
	_, err = w.Write(data)
	return err
}

func readFramedMessage(r io.Reader, maxSize int) (PingMessage, error) {
	var lenBuf [4]byte
	if _, err := io.ReadFull(r, lenBuf[:]); err != nil {
		return PingMessage{}, fmt.Errorf("%w: read frame length: %v", ErrMalformedMessage, err)
	}

	frameLen := binary.BigEndian.Uint32(lenBuf[:])
	if frameLen == 0 {
		return PingMessage{}, fmt.Errorf("%w: empty frame", ErrMalformedMessage)
	}
	if int(frameLen) > maxSize {
		return PingMessage{}, fmt.Errorf("%w: %d bytes (max %d)", ErrOversizedMessage, frameLen, maxSize)
	}

	payload := make([]byte, frameLen)
	if _, err := io.ReadFull(r, payload); err != nil {
		return PingMessage{}, fmt.Errorf("%w: read frame payload: %v", ErrMalformedMessage, err)
	}

	var msg PingMessage
	dec := json.NewDecoder(bytes.NewReader(payload))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&msg); err != nil {
		return PingMessage{}, fmt.Errorf("%w: decode JSON: %v", ErrMalformedMessage, err)
	}
	if dec.More() {
		return PingMessage{}, fmt.Errorf("%w: trailing data in JSON frame", ErrMalformedMessage)
	}
	return msg, nil
}

type nonceCache struct {
	mu      sync.Mutex
	window  time.Duration
	entries map[string]time.Time
}

func newNonceCache(window time.Duration) *nonceCache {
	return &nonceCache{
		window:  window,
		entries: make(map[string]time.Time),
	}
}

func (c *nonceCache) MarkIfNew(sender peer.ID, nonce []byte, now time.Time) bool {
	c.mu.Lock()
	defer c.mu.Unlock()

	cutoff := now.Add(-c.window)
	for k, ts := range c.entries {
		if ts.Before(cutoff) {
			delete(c.entries, k)
		}
	}

	key := sender.String() + ":" + hex.EncodeToString(nonce)
	if _, exists := c.entries[key]; exists {
		return false
	}
	c.entries[key] = now
	return true
}
