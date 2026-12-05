package discovery

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"

	pubsub "github.com/libp2p/go-libp2p-pubsub"
	"github.com/libp2p/go-libp2p/core/peer"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
)

const (
	RepoAnnouncementVersion       uint16 = 1
	RepoAnnouncementSigningDomain        = "peerforge:repo-announcement:v1"
	MsgTypeRepositoryAnnouncement        = "REPOSITORY_ANNOUNCEMENT"
)

var (
	ErrInvalidRepoAnnouncement = errors.New("invalid repository announcement")
)

// RepositoryAnnouncement is a signed GossipSub message advertising a repository's availability.
type RepositoryAnnouncement struct {
	Version      uint16 `json:"version"`
	Type         string `json:"type"`
	RID          string `json:"rid"`
	SenderPeerID string `json:"sender_peer_id"`
	RefsDigest   string `json:"refs_digest"`
	Timestamp    int64  `json:"timestamp"`
	Nonce        []byte `json:"nonce"`
	Signature    []byte `json:"signature"`
}

// BuildSignedRepoAnnouncement creates and signs a REPOSITORY_ANNOUNCEMENT message.
func BuildSignedRepoAnnouncement(id *identity.Identity, rid, refsDigest string, now time.Time) (RepositoryAnnouncement, error) {
	if id == nil {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: identity is nil", identity.ErrInvalidIdentity)
	}
	if !isValidHex64(rid) {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: invalid RID %q", ErrInvalidRepoAnnouncement, rid)
	}
	if !isValidHex64(refsDigest) {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: invalid refs_digest %q", ErrInvalidRepoAnnouncement, refsDigest)
	}

	nonce := make([]byte, AnnouncementNonceSize)
	if _, err := rand.Read(nonce); err != nil {
		return RepositoryAnnouncement{}, fmt.Errorf("generate repo announcement nonce: %w", err)
	}

	msg := RepositoryAnnouncement{
		Version:      RepoAnnouncementVersion,
		Type:         MsgTypeRepositoryAnnouncement,
		RID:          rid,
		SenderPeerID: id.PeerID().String(),
		RefsDigest:   refsDigest,
		Timestamp:    now.Unix(),
		Nonce:        nonce,
	}

	payload, err := RepoAnnouncementSigningPayload(msg)
	if err != nil {
		return RepositoryAnnouncement{}, err
	}
	sig, err := id.Sign(payload)
	if err != nil {
		return RepositoryAnnouncement{}, fmt.Errorf("sign repository announcement: %w", err)
	}
	msg.Signature = sig
	return msg, nil
}

// RepoAnnouncementSigningPayload returns the deterministic, domain-separated bytes signed and verified.
func RepoAnnouncementSigningPayload(msg RepositoryAnnouncement) ([]byte, error) {
	if len(msg.Type) > 0xFFFF || len(msg.RID) > 0xFFFF || len(msg.SenderPeerID) > 0xFFFF ||
		len(msg.RefsDigest) > 0xFFFF || len(msg.Nonce) > 0xFFFF {
		return nil, fmt.Errorf("%w: field exceeds uint16 limit", ErrInvalidRepoAnnouncement)
	}

	buf := make([]byte, 0, 200)
	buf = append(buf, RepoAnnouncementSigningDomain...)
	buf = binary.BigEndian.AppendUint16(buf, msg.Version)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.Type)))
	buf = append(buf, msg.Type...)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.RID)))
	buf = append(buf, msg.RID...)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.SenderPeerID)))
	buf = append(buf, msg.SenderPeerID...)
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.RefsDigest)))
	buf = append(buf, msg.RefsDigest...)
	buf = binary.BigEndian.AppendUint64(buf, uint64(msg.Timestamp))
	buf = binary.BigEndian.AppendUint16(buf, uint16(len(msg.Nonce)))
	buf = append(buf, msg.Nonce...)
	return buf, nil
}

// DecodeAndVerifyRepoAnnouncement validates size limits, JSON structure, RID, refs_digest,
// version, timestamp, publisher identity, Ed25519 signature, and replay protection.
func DecodeAndVerifyRepoAnnouncement(
	data []byte,
	maxSize int,
	expectedPublisher peer.ID,
	now time.Time,
	cache *ReplayCache,
) (RepositoryAnnouncement, error) {
	if len(data) == 0 {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: empty payload", ErrInvalidRepoAnnouncement)
	}
	if maxSize > 0 && len(data) > maxSize {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: %d bytes (max %d)", ErrOversizedAnnouncement, len(data), maxSize)
	}

	var msg RepositoryAnnouncement
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&msg); err != nil {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: decode JSON: %v", ErrInvalidRepoAnnouncement, err)
	}
	if dec.More() {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: trailing data", ErrInvalidRepoAnnouncement)
	}

	if msg.Version != RepoAnnouncementVersion {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: got %d, want %d", ErrUnsupportedAnnouncementV, msg.Version, RepoAnnouncementVersion)
	}
	if msg.Type != MsgTypeRepositoryAnnouncement {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: unknown type %q", ErrInvalidRepoAnnouncement, msg.Type)
	}
	if !isValidHex64(msg.RID) {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: invalid RID %q", ErrInvalidRepoAnnouncement, msg.RID)
	}
	if !isValidHex64(msg.RefsDigest) {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: invalid refs_digest %q", ErrInvalidRepoAnnouncement, msg.RefsDigest)
	}
	if len(msg.Nonce) != AnnouncementNonceSize {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: invalid nonce length %d", ErrInvalidRepoAnnouncement, len(msg.Nonce))
	}

	skew := now.Sub(time.Unix(msg.Timestamp, 0))
	if skew < 0 {
		skew = -skew
	}
	if skew > AnnouncementMaxClockSkew {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: skew %v exceeds %v", ErrStaleAnnouncement, skew, AnnouncementMaxClockSkew)
	}

	senderID, err := peer.Decode(msg.SenderPeerID)
	if err != nil || senderID == "" {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: malformed sender peer ID %q", ErrInvalidRepoAnnouncement, msg.SenderPeerID)
	}
	if expectedPublisher != "" && senderID != expectedPublisher {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: claimed %s, publisher %s", ErrAnnouncementPeerMismatch, senderID, expectedPublisher)
	}

	pubKey, err := senderID.ExtractPublicKey()
	if err != nil {
		return RepositoryAnnouncement{}, fmt.Errorf("%w: extract public key: %v", ErrInvalidRepoAnnouncement, err)
	}
	payload, err := RepoAnnouncementSigningPayload(msg)
	if err != nil {
		return RepositoryAnnouncement{}, err
	}
	if err := identity.VerifyWithPeerID(senderID, pubKey, payload, msg.Signature); err != nil {
		return RepositoryAnnouncement{}, err
	}

	if cache != nil && !cache.MarkIfNew(senderID, msg.Nonce, now) {
		return RepositoryAnnouncement{}, ErrAnnouncementReplay
	}
	return msg, nil
}

// RepoGossipService manages publishing and streaming validated repository announcements over GossipSub.
type RepoGossipService struct {
	id             *identity.Identity
	topicName      string
	maxMessageSize int

	ps          *pubsub.PubSub
	topic       *pubsub.Topic
	sub         *pubsub.Subscription
	replayCache *ReplayCache

	subMu       sync.Mutex
	subscribers map[uint64]chan RepositoryAnnouncement
	nextSubID   uint64

	cancel    context.CancelFunc
	wg        sync.WaitGroup
	closeOnce sync.Once
	mu        sync.RWMutex
	closed    bool
}

// NewRepoGossipService attaches the repository announcement topic to an existing PubSub router.
func NewRepoGossipService(ctx context.Context, ps *pubsub.PubSub, id *identity.Identity, cfg config.Config) (*RepoGossipService, error) {
	if ps == nil {
		return nil, errors.New("pubsub instance is nil")
	}
	if id == nil {
		return nil, fmt.Errorf("%w: identity is nil", identity.ErrInvalidIdentity)
	}
	if err := cfg.Validate(); err != nil {
		return nil, err
	}

	svc := &RepoGossipService{
		id:             id,
		topicName:      cfg.RepoAnnouncementTopic,
		maxMessageSize: cfg.MaxMessageSize,
		ps:             ps,
		replayCache:    NewReplayCache(AnnouncementReplayWindow),
		subscribers:    make(map[uint64]chan RepositoryAnnouncement),
	}

	if err := ps.RegisterTopicValidator(cfg.RepoAnnouncementTopic, svc.validateMessage); err != nil {
		return nil, fmt.Errorf("register repo topic validator: %w", err)
	}

	topic, err := ps.Join(cfg.RepoAnnouncementTopic)
	if err != nil {
		_ = ps.UnregisterTopicValidator(cfg.RepoAnnouncementTopic)
		return nil, fmt.Errorf("join repo topic %q: %w", cfg.RepoAnnouncementTopic, err)
	}

	sub, err := topic.Subscribe()
	if err != nil {
		_ = topic.Close()
		_ = ps.UnregisterTopicValidator(cfg.RepoAnnouncementTopic)
		return nil, fmt.Errorf("subscribe repo topic %q: %w", cfg.RepoAnnouncementTopic, err)
	}

	loopCtx, cancel := context.WithCancel(context.WithoutCancel(ctx))
	svc.topic = topic
	svc.sub = sub
	svc.cancel = cancel

	svc.wg.Add(1)
	go svc.readLoop(loopCtx)

	return svc, nil
}

// Publish signs and publishes a REPOSITORY_ANNOUNCEMENT for rid and refsDigest.
func (r *RepoGossipService) Publish(ctx context.Context, rid, refsDigest string) error {
	r.mu.RLock()
	isClosed := r.closed
	r.mu.RUnlock()
	if isClosed {
		return ErrGossipClosed
	}

	msg, err := BuildSignedRepoAnnouncement(r.id, rid, refsDigest, time.Now())
	if err != nil {
		return err
	}
	data, err := json.Marshal(msg)
	if err != nil {
		return fmt.Errorf("marshal repo announcement: %w", err)
	}
	if len(data) > r.maxMessageSize {
		return fmt.Errorf("%w: %d bytes (max %d)", ErrOversizedAnnouncement, len(data), r.maxMessageSize)
	}
	return r.topic.Publish(ctx, data)
}

// Subscribe registers a stream subscriber for validated repository announcements and returns a cleanup function.
func (r *RepoGossipService) Subscribe() (<-chan RepositoryAnnouncement, func()) {
	r.subMu.Lock()
	defer r.subMu.Unlock()

	id := r.nextSubID
	r.nextSubID++
	ch := make(chan RepositoryAnnouncement, 32)
	r.subscribers[id] = ch

	unsubscribe := func() {
		r.subMu.Lock()
		if existing, ok := r.subscribers[id]; ok {
			delete(r.subscribers, id)
			close(existing)
		}
		r.subMu.Unlock()
	}
	return ch, unsubscribe
}

func (r *RepoGossipService) validateMessage(_ context.Context, _ peer.ID, msg *pubsub.Message) pubsub.ValidationResult {
	if msg == nil {
		return pubsub.ValidationReject
	}
	_, err := DecodeAndVerifyRepoAnnouncement(msg.Data, r.maxMessageSize, msg.GetFrom(), time.Now(), r.replayCache)
	if err != nil {
		if errors.Is(err, ErrAnnouncementReplay) {
			return pubsub.ValidationIgnore
		}
		return pubsub.ValidationReject
	}
	return pubsub.ValidationAccept
}

func (r *RepoGossipService) readLoop(ctx context.Context) {
	defer r.wg.Done()
	defer func() {
		r.subMu.Lock()
		for id, ch := range r.subscribers {
			delete(r.subscribers, id)
			close(ch)
		}
		r.subMu.Unlock()
	}()

	for {
		msg, err := r.sub.Next(ctx)
		if err != nil {
			return
		}
		decoded, err := DecodeAndVerifyRepoAnnouncement(msg.Data, r.maxMessageSize, msg.GetFrom(), time.Now(), nil)
		if err != nil {
			continue
		}

		r.subMu.Lock()
		for _, ch := range r.subscribers {
			select {
			case ch <- decoded:
			default:
			}
		}
		r.subMu.Unlock()
	}
}

// Close shuts down the repository GossipSub topic, subscription, and validator.
func (r *RepoGossipService) Close() error {
	var closeErr error
	r.closeOnce.Do(func() {
		r.mu.Lock()
		r.closed = true
		r.mu.Unlock()

		if r.cancel != nil {
			r.cancel()
		}
		if r.sub != nil {
			r.sub.Cancel()
		}
		r.wg.Wait()

		if r.topic != nil {
			if err := r.topic.Close(); err != nil {
				closeErr = err
			}
		}
		_ = r.ps.UnregisterTopicValidator(r.topicName)
	})
	return closeErr
}

func isValidHex64(s string) bool {
	if len(s) != 64 {
		return false
	}
	decoded, err := hex.DecodeString(s)
	return err == nil && len(decoded) == 32 && s == hex.EncodeToString(decoded)
}
