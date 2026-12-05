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

func TestRepoGossipSubPublishAndStream(t *testing.T) {
	ctx := context.Background()
	idA, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "a.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(A) error = %v", err)
	}
	idB, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "b.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(B) error = %v", err)
	}

	cfg := config.Default()
	hA, err := transport.NewHost(ctx, idA, cfg)
	if err != nil {
		t.Fatalf("NewHost(A) error = %v", err)
	}
	defer func() { _ = hA.Close() }()

	hB, err := transport.NewHost(ctx, idB, cfg)
	if err != nil {
		t.Fatalf("NewHost(B) error = %v", err)
	}
	defer func() { _ = hB.Close() }()

	gsA, err := NewGossipService(ctx, hA.Libp2pHost(), idA, cfg)
	if err != nil {
		t.Fatalf("NewGossipService(A) error = %v", err)
	}
	defer func() { _ = gsA.Close() }()

	gsB, err := NewGossipService(ctx, hB.Libp2pHost(), idB, cfg)
	if err != nil {
		t.Fatalf("NewGossipService(B) error = %v", err)
	}
	defer func() { _ = gsB.Close() }()

	repoA, err := NewRepoGossipService(ctx, gsA.PubSub(), idA, cfg)
	if err != nil {
		t.Fatalf("NewRepoGossipService(A) error = %v", err)
	}
	defer func() { _ = repoA.Close() }()

	repoB, err := NewRepoGossipService(ctx, gsB.PubSub(), idB, cfg)
	if err != nil {
		t.Fatalf("NewRepoGossipService(B) error = %v", err)
	}
	defer func() { _ = repoB.Close() }()

	if _, err := hA.Connect(ctx, hB.FullAddrs()[0]); err != nil {
		t.Fatalf("Connect() error = %v", err)
	}
	time.Sleep(300 * time.Millisecond)

	chB, unsubB := repoB.Subscribe()
	defer unsubB()

	rid := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	digest := "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

	// Publish a spoofed/invalid raw message first; validator must drop it.
	spoofed, _ := BuildSignedRepoAnnouncement(idB, rid, digest, time.Now())
	spoofBytes, _ := json.Marshal(spoofed)
	_ = repoA.topic.Publish(ctx, spoofBytes)

	if err := repoA.Publish(ctx, rid, digest); err != nil {
		t.Fatalf("repoA.Publish() error = %v", err)
	}

	select {
	case ev := <-chB:
		if ev.RID != rid || ev.RefsDigest != digest || ev.SenderPeerID != idA.PeerID().String() {
			t.Fatalf("unexpected repo announcement: %+v", ev)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for repository announcement")
	}
}

func TestRepoAnnouncementValidationAndReplay(t *testing.T) {
	idA, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "a.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(A) error = %v", err)
	}
	idB, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "b.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(B) error = %v", err)
	}

	rid := "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	digest := "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
	now := time.Now()

	valid, err := BuildSignedRepoAnnouncement(idA, rid, digest, now)
	if err != nil {
		t.Fatalf("BuildSignedRepoAnnouncement() error = %v", err)
	}
	validBytes, _ := json.Marshal(valid)

	cache := NewReplayCache(AnnouncementReplayWindow)
	if _, err := DecodeAndVerifyRepoAnnouncement(validBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, cache); err != nil {
		t.Fatalf("valid announcement rejected: %v", err)
	}
	if _, err := DecodeAndVerifyRepoAnnouncement(validBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, cache); !errors.Is(err, ErrAnnouncementReplay) {
		t.Fatalf("replayed announcement error = %v, want ErrAnnouncementReplay", err)
	}

	// Bad signature
	badSig := valid
	badSig.Signature = append([]byte(nil), valid.Signature...)
	badSig.Signature[0] ^= 0xFF
	badSigBytes, _ := json.Marshal(badSig)
	if _, err := DecodeAndVerifyRepoAnnouncement(badSigBytes, config.DefaultMaxMessageSize, idA.PeerID(), now, nil); !errors.Is(err, identity.ErrInvalidSignature) {
		t.Fatalf("bad sig error = %v, want ErrInvalidSignature", err)
	}

	// Mismatched publisher
	if _, err := DecodeAndVerifyRepoAnnouncement(validBytes, config.DefaultMaxMessageSize, idB.PeerID(), now, nil); !errors.Is(err, ErrAnnouncementPeerMismatch) {
		t.Fatalf("mismatched peer error = %v, want ErrAnnouncementPeerMismatch", err)
	}

	// Oversized
	if _, err := DecodeAndVerifyRepoAnnouncement(validBytes, 10, idA.PeerID(), now, nil); !errors.Is(err, ErrOversizedAnnouncement) {
		t.Fatalf("oversized error = %v, want ErrOversizedAnnouncement", err)
	}

	// Invalid RID
	if _, err := BuildSignedRepoAnnouncement(idA, "bad-rid", digest, now); !errors.Is(err, ErrInvalidRepoAnnouncement) {
		t.Fatalf("invalid RID error = %v, want ErrInvalidRepoAnnouncement", err)
	}
}
