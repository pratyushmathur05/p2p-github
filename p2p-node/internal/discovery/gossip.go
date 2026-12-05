package discovery

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"

	pubsub "github.com/libp2p/go-libp2p-pubsub"
	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/peer"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
)

var (
	// ErrGossipClosed indicates an operation was attempted after GossipService was closed.
	ErrGossipClosed = errors.New("gossip service is closed")
)

// GossipService manages GossipSub initialization, topic validation, publishing, and subscription
// for signed PeerForge node announcements.
type GossipService struct {
	host           host.Host
	id             *identity.Identity
	topicName      string
	maxMessageSize int

	ps          *pubsub.PubSub
	topic       *pubsub.Topic
	sub         *pubsub.Subscription
	replayCache *ReplayCache

	events           chan NodeAnnouncement
	psCancel         context.CancelFunc
	cancel           context.CancelFunc
	announcerCancel  context.CancelFunc
	announcerStarted bool
	wg               sync.WaitGroup
	closeOnce        sync.Once
	mu               sync.RWMutex
	closed           bool
}

// NewGossipService initializes GossipSub on h, registers topic validation, joins the announcement topic,
// and starts receiving validated announcements.
func NewGossipService(ctx context.Context, h host.Host, id *identity.Identity, cfg config.Config) (*GossipService, error) {
	if h == nil {
		return nil, errors.New("libp2p host is nil")
	}
	if id == nil {
		return nil, fmt.Errorf("%w: identity is nil", identity.ErrInvalidIdentity)
	}
	if err := cfg.Validate(); err != nil {
		return nil, err
	}

	// Detach GossipSub's internal router context from caller ctx cancellation so
	// PublishGoodbye can still flush during graceful shutdown before Close() is called.
	psCtx, psCancel := context.WithCancel(context.WithoutCancel(ctx))
	ps, err := pubsub.NewGossipSub(psCtx, h, pubsub.WithMaxMessageSize(cfg.MaxMessageSize))
	if err != nil {
		psCancel()
		return nil, fmt.Errorf("create GossipSub: %w", err)
	}

	svc := &GossipService{
		host:           h,
		id:             id,
		topicName:      cfg.NodeAnnouncementTopic,
		maxMessageSize: cfg.MaxMessageSize,
		ps:             ps,
		psCancel:       psCancel,
		replayCache:    NewReplayCache(AnnouncementReplayWindow),
		events:         make(chan NodeAnnouncement, 64),
	}

	if err := ps.RegisterTopicValidator(cfg.NodeAnnouncementTopic, svc.validateMessage); err != nil {
		return nil, fmt.Errorf("register topic validator: %w", err)
	}

	topic, err := ps.Join(cfg.NodeAnnouncementTopic)
	if err != nil {
		_ = ps.UnregisterTopicValidator(cfg.NodeAnnouncementTopic)
		return nil, fmt.Errorf("join topic %q: %w", cfg.NodeAnnouncementTopic, err)
	}

	sub, err := topic.Subscribe()
	if err != nil {
		_ = topic.Close()
		_ = ps.UnregisterTopicValidator(cfg.NodeAnnouncementTopic)
		return nil, fmt.Errorf("subscribe to topic %q: %w", cfg.NodeAnnouncementTopic, err)
	}

	loopCtx, cancel := context.WithCancel(psCtx)
	svc.topic = topic
	svc.sub = sub
	svc.cancel = cancel

	svc.wg.Add(1)
	go svc.readLoop(loopCtx)

	return svc, nil
}

// PubSub returns the underlying GossipSub instance so additional topics can share the same router.
func (g *GossipService) PubSub() *pubsub.PubSub {
	return g.ps
}

// Events returns a read-only channel of cryptographically validated node announcements and goodbyes.
func (g *GossipService) Events() <-chan NodeAnnouncement {
	return g.events
}

// StartAnnouncer publishes an initial signed NODE_ANNOUNCEMENT and periodically republishes
// on interval until ctx is canceled or Close is called. Temporary publish failures are ignored.
func (g *GossipService) StartAnnouncer(ctx context.Context, interval time.Duration) {
	if interval <= 0 {
		return
	}
	g.mu.Lock()
	if g.closed || g.announcerStarted {
		g.mu.Unlock()
		return
	}
	g.announcerStarted = true
	loopCtx, cancel := context.WithCancel(ctx)
	g.announcerCancel = cancel
	g.wg.Add(1)
	g.mu.Unlock()

	go func() {
		defer g.wg.Done()

		_ = g.PublishAnnouncement(loopCtx)

		ticker := time.NewTicker(interval)
		defer ticker.Stop()

		for {
			select {
			case <-loopCtx.Done():
				return
			case <-ticker.C:
				_ = g.PublishAnnouncement(loopCtx)
			}
		}
	}()
}

// PublishAnnouncement signs and publishes a NODE_ANNOUNCEMENT containing this host's current addresses.
func (g *GossipService) PublishAnnouncement(ctx context.Context) error {
	rawAddrs := g.host.Addrs()
	addrs := make([]string, 0, len(rawAddrs))
	for _, a := range rawAddrs {
		addrs = append(addrs, a.String())
	}
	msg, err := BuildSignedAnnouncement(g.id, MsgTypeNodeAnnouncement, addrs, time.Now())
	if err != nil {
		return err
	}
	return g.publish(ctx, msg)
}

// PublishGoodbye signs and publishes a PEER_GOODBYE announcement.
func (g *GossipService) PublishGoodbye(ctx context.Context) error {
	msg, err := BuildSignedAnnouncement(g.id, MsgTypePeerGoodbye, nil, time.Now())
	if err != nil {
		return err
	}
	return g.publish(ctx, msg)
}

// PublishRawBytes publishes pre-encoded bytes to the topic (primarily useful for testing validation).
func (g *GossipService) PublishRawBytes(ctx context.Context, data []byte) error {
	g.mu.RLock()
	isClosed := g.closed
	g.mu.RUnlock()
	if isClosed {
		return ErrGossipClosed
	}
	return g.topic.Publish(ctx, data)
}

func (g *GossipService) publish(ctx context.Context, msg NodeAnnouncement) error {
	g.mu.RLock()
	isClosed := g.closed
	g.mu.RUnlock()
	if isClosed {
		return ErrGossipClosed
	}

	data, err := json.Marshal(msg)
	if err != nil {
		return fmt.Errorf("marshal announcement: %w", err)
	}
	if len(data) > g.maxMessageSize {
		return fmt.Errorf("%w: %d bytes (max %d)", ErrOversizedAnnouncement, len(data), g.maxMessageSize)
	}
	return g.topic.Publish(ctx, data)
}

func (g *GossipService) validateMessage(_ context.Context, _ peer.ID, msg *pubsub.Message) pubsub.ValidationResult {
	if msg == nil {
		return pubsub.ValidationReject
	}
	_, err := DecodeAndVerifyAnnouncement(msg.Data, g.maxMessageSize, msg.GetFrom(), time.Now(), g.replayCache)
	if err != nil {
		if errors.Is(err, ErrAnnouncementReplay) {
			return pubsub.ValidationIgnore
		}
		return pubsub.ValidationReject
	}
	return pubsub.ValidationAccept
}

func (g *GossipService) readLoop(ctx context.Context) {
	defer g.wg.Done()
	defer close(g.events)

	for {
		msg, err := g.sub.Next(ctx)
		if err != nil {
			return
		}
		// Topic validator has already verified the message; decode without re-checking replay cache.
		decoded, err := DecodeAndVerifyAnnouncement(msg.Data, g.maxMessageSize, msg.GetFrom(), time.Now(), nil)
		if err != nil {
			continue
		}
		select {
		case g.events <- decoded:
		case <-ctx.Done():
			return
		}
	}
}

// Close cancels the subscription, closes the topic, unregisters the validator, and waits for cleanup.
func (g *GossipService) Close() error {
	var closeErr error
	g.closeOnce.Do(func() {
		g.mu.Lock()
		g.closed = true
		annCancel := g.announcerCancel
		g.mu.Unlock()

		if annCancel != nil {
			annCancel()
		}
		if g.cancel != nil {
			g.cancel()
		}
		if g.sub != nil {
			g.sub.Cancel()
		}
		g.wg.Wait()

		if g.topic != nil {
			if err := g.topic.Close(); err != nil {
				closeErr = err
			}
		}
		_ = g.ps.UnregisterTopicValidator(g.topicName)
		if g.psCancel != nil {
			g.psCancel()
		}
	})
	return closeErr
}
