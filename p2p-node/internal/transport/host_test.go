package transport

import (
	"context"
	"errors"
	"fmt"
	"net"
	"path/filepath"
	"testing"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
)

func loadTestIdentity(t *testing.T, name string) *identity.Identity {
	t.Helper()
	keyPath := filepath.Join(t.TempDir(), name+".key")
	id, _, err := identity.LoadOrCreate(keyPath)
	if err != nil {
		t.Fatalf("LoadOrCreate(%s) error = %v", name, err)
	}
	return id
}

func TestHostStartsWithPersistedIdentity(t *testing.T) {
	ctx := context.Background()
	id := loadTestIdentity(t, "node-a")

	h, err := NewHost(ctx, id, config.Default())
	if err != nil {
		t.Fatalf("NewHost() error = %v", err)
	}
	defer func() {
		if err := h.Close(); err != nil {
			t.Errorf("Close() error = %v", err)
		}
	}()

	if h.PeerID() != id.PeerID() {
		t.Fatalf("host PeerID = %s, want %s", h.PeerID(), id.PeerID())
	}
	if len(h.Addrs()) == 0 {
		t.Fatal("host has no listening addresses")
	}
	if len(h.FullAddrs()) == 0 {
		t.Fatal("host has no full /p2p multiaddrs")
	}
}

func TestHostRejectsInvalidListenAddressAndPortConflict(t *testing.T) {
	ctx := context.Background()
	id1 := loadTestIdentity(t, "node-1")

	badCfg := config.Default()
	badCfg.ListenAddrs = []string{"not-a-multiaddr"}
	if _, err := NewHost(ctx, id1, badCfg); !errors.Is(err, config.ErrInvalidConfig) {
		t.Fatalf("NewHost(invalid addr) error = %v, want ErrInvalidConfig", err)
	}

	// Occupy a TCP port with a standard listener and verify NewHost fails cleanly on port conflict.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("net.Listen() error = %v", err)
	}
	defer func() { _ = ln.Close() }()

	tcpAddr := ln.Addr().(*net.TCPAddr)
	id2 := loadTestIdentity(t, "node-2")
	conflictCfg := config.Default()
	conflictCfg.ListenAddrs = []string{fmt.Sprintf("/ip4/127.0.0.1/tcp/%d", tcpAddr.Port)}
	h2, err := NewHost(ctx, id2, conflictCfg)
	if err == nil {
		_ = h2.Close()
		t.Fatalf("expected port conflict error when binding host to occupied port %d", tcpAddr.Port)
	}
}

func TestHostShutdownReleasesResourcesAndDistinctPeerIDs(t *testing.T) {
	ctx := context.Background()
	id1 := loadTestIdentity(t, "peer-1")
	id2 := loadTestIdentity(t, "peer-2")

	h1, err := NewHost(ctx, id1, config.Default())
	if err != nil {
		t.Fatalf("NewHost(h1) error = %v", err)
	}
	h2, err := NewHost(ctx, id2, config.Default())
	if err != nil {
		_ = h1.Close()
		t.Fatalf("NewHost(h2) error = %v", err)
	}
	defer func() { _ = h2.Close() }()

	if h1.PeerID() == h2.PeerID() {
		t.Fatalf("expected distinct Peer IDs, both got %s", h1.PeerID())
	}

	if err := h1.Close(); err != nil {
		t.Fatalf("h1.Close() error = %v", err)
	}
	// Closing twice should be safe and idempotent.
	if err := h1.Close(); err != nil {
		t.Fatalf("second h1.Close() error = %v", err)
	}

	if _, err := h1.Connect(ctx, h2.FullAddrs()[0]); !errors.Is(err, ErrHostClosed) {
		t.Fatalf("Connect after Close error = %v, want ErrHostClosed", err)
	}
	if _, err := h1.Ping(ctx, h2.PeerID()); !errors.Is(err, ErrHostClosed) {
		t.Fatalf("Ping after Close error = %v, want ErrHostClosed", err)
	}
}
