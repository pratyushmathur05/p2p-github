package discovery

import (
	"context"
	"encoding/json"
	"errors"
	"path/filepath"
	"testing"
	"time"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
	"github.com/peerforge/p2p-node/internal/transport"
)

func newConnectedGossipPair(t *testing.T, mutate func(*config.Config)) (*transport.Host, *identity.Identity, *GossipService, *transport.Host, *identity.Identity, *GossipService) {
	t.Helper()
	ctx := context.Background()

	idA, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "a.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(A) error = %v", err)
	}
	idB, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "b.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(B) error = %v", err)
	}

	cfgA := config.Default()
	cfgB := config.Default()
	if mutate != nil {
		mutate(&cfgA)
		mutate(&cfgB)
	}

	hA, err := transport.NewHost(ctx, idA, cfgA)
	if err != nil {
		t.Fatalf("NewHost(A) error = %v", err)
	}
	hB, err := transport.NewHost(ctx, idB, cfgB)
	if err != nil {
		_ = hA.Close()
		t.Fatalf("NewHost(B) error = %v", err)
	}

	gsA, err := NewGossipService(ctx, hA.Libp2pHost(), idA, cfgA)
	if err != nil {
		_ = hA.Close()
		_ = hB.Close()
		t.Fatalf("NewGossipService(A) error = %v", err)
	}
	gsB, err := NewGossipService(ctx, hB.Libp2pHost(), idB, cfgB)
	if err != nil {
		_ = gsA.Close()
		_ = hA.Close()
		_ = hB.Close()
		t.Fatalf("NewGossipService(B) error = %v", err)
	}

	t.Cleanup(func() {
		_ = gsA.Close()
		_ = gsB.Close()
		_ = hA.Close()
		_ = hB.Close()
	})

	if _, err := hA.Connect(ctx, hB.FullAddrs()[0]); err != nil {
		t.Fatalf("hA.Connect(hB) error = %v", err)
	}

	// Allow GossipSub mesh grafting between the two peers.
	time.Sleep(300 * time.Millisecond)

	return hA, idA, gsA, hB, idB, gsB
}

func waitForEvent(t *testing.T, ch <-chan NodeAnnouncement, fromPeer string, msgType string) NodeAnnouncement {
	t.Helper()
	timeout := time.After(5 * time.Second)
	for {
		select {
		case ev, ok := <-ch:
			if !ok {
				t.Fatal("gossip events channel closed unexpectedly")
			}
			if ev.SenderPeerID == fromPeer && ev.Type == msgType {
				return ev
			}
		case <-timeout:
			t.Fatalf("timed out waiting for %s from %s", msgType, fromPeer)
		}
	}
}

func TestGossipSubAnnouncementGoodbyeAndShutdown(t *testing.T) {
	hA, _, gsA, _, _, gsB := newConnectedGossipPair(t, nil)
	ctx := context.Background()

	if err := gsA.PublishAnnouncement(ctx); err != nil {
		t.Fatalf("PublishAnnouncement() error = %v", err)
	}
	ann := waitForEvent(t, gsB.Events(), hA.PeerID().String(), MsgTypeNodeAnnouncement)
	if ann.Version != AnnouncementProtocolVersion || len(ann.Addrs) == 0 {
		t.Fatalf("unexpected announcement received: %+v", ann)
	}

	if err := gsA.PublishGoodbye(ctx); err != nil {
		t.Fatalf("PublishGoodbye() error = %v", err)
	}
	bye := waitForEvent(t, gsB.Events(), hA.PeerID().String(), MsgTypePeerGoodbye)
	if len(bye.Addrs) != 0 {
		t.Fatalf("expected empty Addrs on goodbye, got %v", bye.Addrs)
	}

	if err := gsA.Close(); err != nil {
		t.Fatalf("gsA.Close() error = %v", err)
	}
	if err := gsA.PublishAnnouncement(ctx); !errors.Is(err, ErrGossipClosed) {
		t.Fatalf("PublishAnnouncement after Close error = %v, want ErrGossipClosed", err)
	}
	// Events channel must drain and close after Close().
	drainTimeout := time.After(time.Second)
	for {
		select {
		case _, ok := <-gsA.Events():
			if !ok {
				return
			}
		case <-drainTimeout:
			t.Fatal("expected gsA.Events() to be closed after Close()")
		}
	}
}

func TestAnnouncementValidationAndReplayProtection(t *testing.T) {
	idA, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "a.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(A) error = %v", err)
	}
	idB, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "b.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(B) error = %v", err)
	}

	now := time.Now()
	validMsg, err := BuildSignedAnnouncement(idA, MsgTypeNodeAnnouncement, []string{"/ip4/127.0.0.1/tcp/4001"}, now)
	if err != nil {
		t.Fatalf("BuildSignedAnnouncement() error = %v", err)
	}
	validBytes, err := json.Marshal(validMsg)
	if err != nil {
		t.Fatalf("Marshal() error = %v", err)
	}

	cache := NewReplayCache(AnnouncementReplayWindow)

	// 1. Valid message accepted
	if _, err := DecodeAndVerifyAnnouncement(validBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, cache); err != nil {
		t.Fatalf("valid announcement rejected: %v", err)
	}

	// 2. Replay rejected
	if _, err := DecodeAndVerifyAnnouncement(validBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, cache); !errors.Is(err, ErrAnnouncementReplay) {
		t.Fatalf("replayed announcement error = %v, want ErrAnnouncementReplay", err)
	}

	// 3. Invalid signature rejected
	badSig := validMsg
	badSig.Signature = append([]byte(nil), validMsg.Signature...)
	badSig.Signature[0] ^= 0xFF
	badSigBytes, _ := json.Marshal(badSig)
	if _, err := DecodeAndVerifyAnnouncement(badSigBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, nil); !errors.Is(err, identity.ErrInvalidSignature) {
		t.Fatalf("invalid signature error = %v, want ErrInvalidSignature", err)
	}

	// 4. Mismatched Peer ID rejected
	if _, err := DecodeAndVerifyAnnouncement(validBytes, config.DefaultMaxMessageSize, idB.PeerID(), now, nil); !errors.Is(err, ErrAnnouncementPeerMismatch) {
		t.Fatalf("mismatched peer ID error = %v, want ErrAnnouncementPeerMismatch", err)
	}

	// 5. Unsupported version rejected
	badVer := validMsg
	badVer.Version = 99
	badVerBytes, _ := json.Marshal(badVer)
	if _, err := DecodeAndVerifyAnnouncement(badVerBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, nil); !errors.Is(err, ErrUnsupportedAnnouncementV) {
		t.Fatalf("unsupported version error = %v, want ErrUnsupportedAnnouncementV", err)
	}

	// 6. Malformed JSON / unknown field / invalid advertised address rejected
	if _, err := DecodeAndVerifyAnnouncement([]byte(`{"unknown":1}`), config.DefaultMaxMessageSize, "", now, nil); !errors.Is(err, ErrInvalidAnnouncement) {
		t.Fatalf("unknown field JSON error = %v, want ErrInvalidAnnouncement", err)
	}
	badAddrMsg, _ := BuildSignedAnnouncement(idA, MsgTypeNodeAnnouncement, []string{"not-a-multiaddr"}, now)
	badAddrBytes, _ := json.Marshal(badAddrMsg)
	if _, err := DecodeAndVerifyAnnouncement(badAddrBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, nil); !errors.Is(err, ErrInvalidAnnouncement) {
		t.Fatalf("invalid multiaddr error = %v, want ErrInvalidAnnouncement", err)
	}

	// 7. Oversized message rejected before JSON decoding
	if _, err := DecodeAndVerifyAnnouncement(validBytes, 10, idA.PeerID(), now, nil); !errors.Is(err, ErrOversizedAnnouncement) {
		t.Fatalf("oversized message error = %v, want ErrOversizedAnnouncement", err)
	}

	// 8. Stale timestamp rejected
	if _, err := DecodeAndVerifyAnnouncement(validBytes, config.DefaultMaxMessageSize, idA.PeerID(), now.Add(10*time.Minute), nil); !errors.Is(err, ErrStaleAnnouncement) {
		t.Fatalf("stale timestamp error = %v, want ErrStaleAnnouncement", err)
	}
}

func TestGossipSubValidatorDropsSpoofedAndInvalidMessages(t *testing.T) {
	hA, idA, gsA, _, idB, gsB := newConnectedGossipPair(t, nil)
	ctx := context.Background()

	// Peer A publishes a message claiming to be Peer B (signed by Peer A).
	spoofed, err := BuildSignedAnnouncement(idB, MsgTypeNodeAnnouncement, []string{"/ip4/127.0.0.1/tcp/4001"}, time.Now())
	if err != nil {
		t.Fatalf("BuildSignedAnnouncement() error = %v", err)
	}
	spoofBytes, _ := json.Marshal(spoofed)
	_ = gsA.PublishRawBytes(ctx, spoofBytes)

	// Peer A publishes malformed bytes.
	_ = gsA.PublishRawBytes(ctx, []byte("{malformed"))

	// Peer A then publishes a valid announcement; Peer B must receive ONLY the valid one.
	if err := gsA.PublishAnnouncement(ctx); err != nil {
		t.Fatalf("PublishAnnouncement() error = %v", err)
	}

	ev := waitForEvent(t, gsB.Events(), hA.PeerID().String(), MsgTypeNodeAnnouncement)
	if ev.SenderPeerID != idA.PeerID().String() {
		t.Fatalf("expected valid announcement from %s, got %s", idA.PeerID(), ev.SenderPeerID)
	}

	// Ensure no extra/spoofed message slipped through.
	select {
	case extra := <-gsB.Events():
		t.Fatalf("unexpected extra event delivered: %+v", extra)
	case <-time.After(250 * time.Millisecond):
	}
}
