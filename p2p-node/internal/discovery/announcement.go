package discovery

import (
	"bytes"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"

	"github.com/libp2p/go-libp2p/core/peer"
	ma "github.com/multiformats/go-multiaddr"

	"github.com/peerforge/p2p-node/internal/identity"
)

const (
	// AnnouncementProtocolVersion is the schema version for GossipSub node announcements.
	AnnouncementProtocolVersion uint16 = 1

	// AnnouncementSigningDomain provides domain separation so node announcement signatures
	// cannot be confused with signatures from other PeerForge protocols.
	AnnouncementSigningDomain = "peerforge:node-announcement:v1"

	MsgTypeNodeAnnouncement = "NODE_ANNOUNCEMENT"
	MsgTypePeerGoodbye      = "PEER_GOODBYE"

	AnnouncementNonceSize    = 16
	AnnouncementMaxClockSkew = 5 * time.Minute
	AnnouncementReplayWindow = 5 * time.Minute
	MaxAdvertisedAddrs       = 16
)

var (
	ErrInvalidAnnouncement      = errors.New("invalid node announcement")
	ErrUnsupportedAnnouncementV = errors.New("unsupported node announcement version")
	ErrOversizedAnnouncement    = errors.New("node announcement exceeds maximum size")
	ErrAnnouncementPeerMismatch = errors.New("announcement sender peer ID does not match authenticated publisher")
	ErrAnnouncementReplay       = errors.New("replayed node announcement")
	ErrStaleAnnouncement        = errors.New("node announcement timestamp outside allowed window")
)

// NodeAnnouncement represents a signed NODE_ANNOUNCEMENT or PEER_GOODBYE message.
type NodeAnnouncement struct {
	Version      uint16   `json:"version"`
	Type         string   `json:"type"`
	SenderPeerID string   `json:"sender_peer_id"`
	Addrs        []string `json:"addrs,omitempty"`
	Timestamp    int64    `json:"timestamp"`
	Nonce        []byte   `json:"nonce"`
	Signature    []byte   `json:"signature"`
}

// BuildSignedAnnouncement constructs and signs a NODE_ANNOUNCEMENT or PEER_GOODBYE message.
func BuildSignedAnnouncement(id *identity.Identity, msgType string, addrs []string, now time.Time) (NodeAnnouncement, error) {
	if id == nil {
		return NodeAnnouncement{}, fmt.Errorf("%w: identity is nil", identity.ErrInvalidIdentity)
	}
	if msgType != MsgTypeNodeAnnouncement && msgType != MsgTypePeerGoodbye {
		return NodeAnnouncement{}, fmt.Errorf("%w: unsupported message type %q", ErrInvalidAnnouncement, msgType)
	}
	if msgType == MsgTypePeerGoodbye && len(addrs) > 0 {
		return NodeAnnouncement{}, fmt.Errorf("%w: goodbye message must not include addresses", ErrInvalidAnnouncement)
	}
	if len(addrs) > MaxAdvertisedAddrs {
		addrs = addrs[:MaxAdvertisedAddrs]
	}

	nonce := make([]byte, AnnouncementNonceSize)
	if _, err := rand.Read(nonce); err != nil {
		return NodeAnnouncement{}, fmt.Errorf("generate announcement nonce: %w", err)
	}

	msg := NodeAnnouncement{
		Version:      AnnouncementProtocolVersion,
		Type:         msgType,
		SenderPeerID: id.PeerID().String(),
		Addrs:        append([]string(nil), addrs...),
		Timestamp:    now.Unix(),
		Nonce:        nonce,
	}

	payload, err := AnnouncementSigningPayload(msg)
	if err != nil {
		return NodeAnnouncement{}, err
	}
	sig, err := id.Sign(payload)
	if err != nil {
		return NodeAnnouncement{}, fmt.Errorf("sign announcement: %w", err)
	}
	msg.Signature = sig
	return msg, nil
}

// AnnouncementSigningPayload returns the deterministic, domain-separated byte slice signed and verified.
//
// Format:
//
//	domain ("peerforge:node-announcement:v1") ||
//	version (2B BE) ||
//	len(type) (2B BE) || type ||
//	len(senderPeerID) (2B BE) || senderPeerID ||
//	len(addrs) (2B BE) || [len(addr_i) (2B BE) || addr_i]... ||
//	timestamp (8B BE) ||
//	len(nonce) (2B BE) || nonce
func AnnouncementSigningPayload(msg NodeAnnouncement) ([]byte, error) {
	if len(msg.Type) > 0xFFFF || len(msg.SenderPeerID) > 0xFFFF || len(msg.Addrs) > 0xFFFF || len(msg.Nonce) > 0xFFFF {
		return nil, fmt.Errorf("%w: field length exceeds uint16 limit", ErrInvalidAnnouncement)
	}

	buf := make([]byte, 0, 128)
	buf = append(buf, AnnouncementSigningDomain...)
	buf = binary.BigEndian.AppendUint16(buf, msg.Version)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.Type)))
	buf = append(buf, msg.Type...)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.SenderPeerID)))
	buf = append(buf, msg.SenderPeerID...)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.Addrs)))
	for _, addr := range msg.Addrs {
		if len(addr) > 0xFFFF {
			return nil, fmt.Errorf("%w: advertised address too long", ErrInvalidAnnouncement)
		}
		buf = binary.BigEndian.AppendUint16(buf, uint16(len(addr)))
		buf = append(buf, addr...)
	}
	buf = binary.BigEndian.AppendUint64(buf, uint64(msg.Timestamp))
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.Nonce)))
	buf = append(buf, msg.Nonce...)
	return buf, nil
}

// DecodeAndVerifyAnnouncement enforces size limits, JSON structure, version, timestamp,
// sender Peer ID consistency, advertised multiaddr syntax, Ed25519 signature, and replay protection.
func DecodeAndVerifyAnnouncement(
	data []byte,
	maxSize int,
	expectedPublisher peer.ID,
	now time.Time,
	cache *ReplayCache,
) (NodeAnnouncement, error) {
	if len(data) == 0 {
		return NodeAnnouncement{}, fmt.Errorf("%w: empty payload", ErrInvalidAnnouncement)
	}
	if maxSize > 0 && len(data) > maxSize {
		return NodeAnnouncement{}, fmt.Errorf("%w: %d bytes (max %d)", ErrOversizedAnnouncement, len(data), maxSize)
	}

	var msg NodeAnnouncement
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&msg); err != nil {
		return NodeAnnouncement{}, fmt.Errorf("%w: decode JSON: %v", ErrInvalidAnnouncement, err)
	}
	if dec.More() {
		return NodeAnnouncement{}, fmt.Errorf("%w: trailing data after JSON object", ErrInvalidAnnouncement)
	}

	if err := VerifyAnnouncement(msg, expectedPublisher, now, cache); err != nil {
		return NodeAnnouncement{}, err
	}
	return msg, nil
}

// VerifyAnnouncement validates a decoded NodeAnnouncement without trusting GossipSub transport alone.
func VerifyAnnouncement(
	msg NodeAnnouncement,
	expectedPublisher peer.ID,
	now time.Time,
	cache *ReplayCache,
) error {
	if msg.Version != AnnouncementProtocolVersion {
		return fmt.Errorf("%w: got %d, want %d", ErrUnsupportedAnnouncementV, msg.Version, AnnouncementProtocolVersion)
	}
	if msg.Type != MsgTypeNodeAnnouncement && msg.Type != MsgTypePeerGoodbye {
		return fmt.Errorf("%w: unknown type %q", ErrInvalidAnnouncement, msg.Type)
	}
	if len(msg.Nonce) != AnnouncementNonceSize {
		return fmt.Errorf("%w: invalid nonce length %d", ErrInvalidAnnouncement, len(msg.Nonce))
	}

	skew := now.Sub(time.Unix(msg.Timestamp, 0))
	if skew < 0 {
		skew = -skew
	}
	if skew > AnnouncementMaxClockSkew {
		return fmt.Errorf("%w: skew %v exceeds %v", ErrStaleAnnouncement, skew, AnnouncementMaxClockSkew)
	}

	senderID, err := peer.Decode(msg.SenderPeerID)
	if err != nil || senderID == "" {
		return fmt.Errorf("%w: malformed sender peer ID %q", ErrInvalidAnnouncement, msg.SenderPeerID)
	}
	if expectedPublisher != "" && senderID != expectedPublisher {
		return fmt.Errorf("%w: claimed %s, publisher %s", ErrAnnouncementPeerMismatch, senderID, expectedPublisher)
	}

	if msg.Type == MsgTypePeerGoodbye && len(msg.Addrs) > 0 {
		return fmt.Errorf("%w: goodbye must not contain addresses", ErrInvalidAnnouncement)
	}
	if len(msg.Addrs) > MaxAdvertisedAddrs {
		return fmt.Errorf("%w: too many advertised addresses (%d > %d)", ErrInvalidAnnouncement, len(msg.Addrs), MaxAdvertisedAddrs)
	}
	for i, raw := range msg.Addrs {
		if raw == "" {
			return fmt.Errorf("%w: empty advertised address at index %d", ErrInvalidAnnouncement, i)
		}
		if _, err := ma.NewMultiaddr(raw); err != nil {
			return fmt.Errorf("%w: invalid advertised multiaddr %q: %v", ErrInvalidAnnouncement, raw, err)
		}
	}

	pubKey, err := senderID.ExtractPublicKey()
	if err != nil {
		return fmt.Errorf("%w: extract public key from peer ID: %v", ErrInvalidAnnouncement, err)
	}
	payload, err := AnnouncementSigningPayload(msg)
	if err != nil {
		return err
	}
	if err := identity.VerifyWithPeerID(senderID, pubKey, payload, msg.Signature); err != nil {
		return err
	}

	if cache != nil && !cache.MarkIfNew(senderID, msg.Nonce, now) {
		return ErrAnnouncementReplay
	}
	return nil
}

// ReplayCache tracks recently seen (senderPeerID, nonce) pairs to reject replayed announcements.
type ReplayCache struct {
	mu      sync.Mutex
	window  time.Duration
	entries map[string]time.Time
}

// NewReplayCache constructs a ReplayCache retaining nonces for window.
func NewReplayCache(window time.Duration) *ReplayCache {
	return &ReplayCache{
		window:  window,
		entries: make(map[string]time.Time),
	}
}

// MarkIfNew records (sender, nonce) if unseen within the replay window and returns true; returns false on replay.
func (c *ReplayCache) MarkIfNew(sender peer.ID, nonce []byte, now time.Time) bool {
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
