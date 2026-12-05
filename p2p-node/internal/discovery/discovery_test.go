package discovery

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/peer"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
	"github.com/peerforge/p2p-node/internal/transport"
)

func newTestHost(t *testing.T, name string, mutate func(*config.Config)) (*transport.Host, config.Config) {
	t.Helper()
	keyPath := filepath.Join(t.TempDir(), name+".key")
	id, _, err := identity.LoadOrCreate(keyPath)
	if err != nil {
		t.Fatalf("LoadOrCreate(%s) error = %v", name, err)
	}
	cfg := config.Default()
	cfg.DHTMode = "server"
	cfg.DiscoveryInterval = 200 * time.Millisecond
	cfg.DiscoveryTimeout = 5 * time.Second
	if mutate != nil {
		mutate(&cfg)
	}
	h, err := transport.NewHost(context.Background(), id, cfg)
	if err != nil {
		t.Fatalf("NewHost(%s) error = %v", name, err)
	}
	t.Cleanup(func() {
		_ = h.Close()
	})
	return h, cfg
}

func TestParseBootstrapPeersValidation(t *testing.T) {
	if _, err := ParseBootstrapPeers([]string{"not-a-multiaddr"}); err == nil {
		t.Fatal("expected error for invalid multiaddr")
	}
	if _, err := ParseBootstrapPeers([]string{"/ip4/127.0.0.1/tcp/4001"}); err == nil {
		t.Fatal("expected error for multiaddr missing /p2p/<peerID>")
	}
}

func TestDHTInitializationBootstrapAndShutdown(t *testing.T) {
	ctx := context.Background()
	bootHost, bootCfg := newTestHost(t, "boot", nil)
	bootDHT, err := NewDHT(bootHost.Libp2pHost(), bootCfg, nil)
	if err != nil {
		t.Fatalf("NewDHT(boot) error = %v", err)
	}
	defer func() { _ = bootDHT.Close() }()

	if err := bootDHT.Bootstrap(ctx); err != nil {
		t.Fatalf("bootDHT.Bootstrap() error = %v", err)
	}

	nodeHost, nodeCfg := newTestHost(t, "node", func(c *config.Config) {
		c.BootstrapPeers = []string{bootHost.FullAddrs()[0]}
		c.DHTMode = "client"
	})
	bootInfos, err := ParseBootstrapPeers(nodeCfg.BootstrapPeers)
	if err != nil {
		t.Fatalf("ParseBootstrapPeers() error = %v", err)
	}

	connected, errs := ConnectBootstrapPeers(ctx, nodeHost.Libp2pHost(), bootInfos, 2*time.Second)
	if len(errs) != 0 || connected != 1 {
		t.Fatalf("ConnectBootstrapPeers() connected=%d, errs=%v", connected, errs)
	}
	// Calling again should reuse the existing connection without error.
	connected2, errs2 := ConnectBootstrapPeers(ctx, nodeHost.Libp2pHost(), bootInfos, 2*time.Second)
	if len(errs2) != 0 || connected2 != 1 {
		t.Fatalf("second ConnectBootstrapPeers() connected=%d, errs=%v", connected2, errs2)
	}

	nodeDHT, err := NewDHT(nodeHost.Libp2pHost(), nodeCfg, bootInfos)
	if err != nil {
		t.Fatalf("NewDHT(node) error = %v", err)
	}
	if err := nodeDHT.Bootstrap(ctx); err != nil {
		t.Fatalf("nodeDHT.Bootstrap() error = %v", err)
	}

	if err := nodeDHT.Close(); err != nil {
		t.Fatalf("nodeDHT.Close() error = %v", err)
	}
	if err := nodeDHT.Close(); err != nil {
		t.Fatalf("second nodeDHT.Close() error = %v", err)
	}
	if err := nodeDHT.Bootstrap(ctx); !errors.Is(err, ErrDHTClosed) {
		t.Fatalf("Bootstrap after Close error = %v, want ErrDHTClosed", err)
	}
}

func TestBootstrapConnectionFailureHandled(t *testing.T) {
	ctx := context.Background()
	// Create and immediately close an unreachable peer so its address is syntactically valid but closed.
	deadHost, _ := newTestHost(t, "dead", nil)
	deadAddr := deadHost.FullAddrs()[0]
	_ = deadHost.Close()

	nodeHost, _ := newTestHost(t, "node", nil)
	infos, err := ParseBootstrapPeers([]string{deadAddr})
	if err != nil {
		t.Fatalf("ParseBootstrapPeers() error = %v", err)
	}

	connected, errs := ConnectBootstrapPeers(ctx, nodeHost.Libp2pHost(), infos, 500*time.Millisecond)
	if connected != 0 || len(errs) != 1 {
		t.Fatalf("expected 0 connected and 1 error for dead bootstrap peer, got connected=%d errs=%v", connected, errs)
	}
}

func TestRendezvousAdvertiseAndDiscoverMultiplePeers(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	// Local DHT bootstrap/server node.
	bootHost, bootCfg := newTestHost(t, "dht-boot", nil)
	bootDHT, err := NewDHT(bootHost.Libp2pHost(), bootCfg, nil)
	if err != nil {
		t.Fatalf("NewDHT(boot) error = %v", err)
	}
	defer func() { _ = bootDHT.Close() }()
	if err := bootDHT.Bootstrap(ctx); err != nil {
		t.Fatalf("bootDHT.Bootstrap() error = %v", err)
	}

	bootInfos, err := ParseBootstrapPeers([]string{bootHost.FullAddrs()[0]})
	if err != nil {
		t.Fatalf("ParseBootstrapPeers() error = %v", err)
	}

	startPeer := func(name string) (*transport.Host, *DHTService, *RendezvousService) {
		h, cfg := newTestHost(t, name, func(c *config.Config) {
			c.BootstrapPeers = []string{bootHost.FullAddrs()[0]}
		})
		connected, errs := ConnectBootstrapPeers(ctx, h.Libp2pHost(), bootInfos, 2*time.Second)
		if len(errs) != 0 || connected != 1 {
			t.Fatalf("%s ConnectBootstrapPeers() connected=%d errs=%v", name, connected, errs)
		}
		d, err := NewDHT(h.Libp2pHost(), cfg, bootInfos)
		if err != nil {
			t.Fatalf("NewDHT(%s) error = %v", name, err)
		}
		if err := d.Bootstrap(ctx); err != nil {
			t.Fatalf("Bootstrap(%s) error = %v", name, err)
		}
		rv, err := NewRendezvousService(d.DHT(), h.Libp2pHost(), cfg.RendezvousNamespace, cfg.DiscoveryInterval, cfg.DiscoveryTimeout)
		if err != nil {
			t.Fatalf("NewRendezvousService(%s) error = %v", name, err)
		}
		return h, d, rv
	}

	hA, dA, rvA := startPeer("peer-a")
	defer func() { _ = rvA.Close(); _ = dA.Close() }()

	hB, dB, rvB := startPeer("peer-b")
	defer func() { _ = rvB.Close(); _ = dB.Close() }()

	hC, dC, rvC := startPeer("peer-c")
	defer func() { _ = rvC.Close(); _ = dC.Close() }()

	// Peer A and Peer B advertise in /peerforge/v1/peers.
	rvA.Start(ctx)
	rvB.Start(ctx)

	// Poll DiscoverPeers from Peer C until both A and B are discovered.
	deadline := time.Now().Add(10 * time.Second)
	var discovered []peer.AddrInfo
	for time.Now().Before(deadline) {
		peers, err := rvC.DiscoverPeers(ctx)
		if err == nil {
			hasA, hasB := false, false
			for _, p := range peers {
				if p.ID == hC.PeerID() {
					t.Fatalf("DiscoverPeers returned self peer ID %s", hC.PeerID())
				}
				if p.ID == hA.PeerID() {
					hasA = true
				}
				if p.ID == hB.PeerID() {
					hasB = true
				}
			}
			if hasA && hasB {
				discovered = peers
				break
			}
		}
		time.Sleep(150 * time.Millisecond)
	}

	if len(discovered) < 2 {
		t.Fatalf("expected Peer C to discover both Peer A and Peer B, got %v", discovered)
	}

	// Verify no duplicate peer IDs in discovered slice.
	seen := make(map[peer.ID]struct{}, len(discovered))
	for _, p := range discovered {
		if _, dup := seen[p.ID]; dup {
			t.Fatalf("duplicate peer %s returned by DiscoverPeers", p.ID)
		}
		seen[p.ID] = struct{}{}
	}
}

func TestRendezvousContextCancellationAndTimeout(t *testing.T) {
	h, cfg := newTestHost(t, "cancel-node", nil)
	d, err := NewDHT(h.Libp2pHost(), cfg, nil)
	if err != nil {
		t.Fatalf("NewDHT() error = %v", err)
	}
	defer func() { _ = d.Close() }()

	rv, err := NewRendezvousService(d.DHT(), h.Libp2pHost(), cfg.RendezvousNamespace, cfg.DiscoveryInterval, 100*time.Millisecond)
	if err != nil {
		t.Fatalf("NewRendezvousService() error = %v", err)
	}
	defer func() { _ = rv.Close() }()

	canceledCtx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := rv.DiscoverPeers(canceledCtx); !errors.Is(err, context.Canceled) {
		t.Fatalf("DiscoverPeers(canceled) error = %v, want context.Canceled", err)
	}

	timeoutCtx, tCancel := context.WithTimeout(context.Background(), 25*time.Millisecond)
	defer tCancel()
	// With no connected peers, FindPeers either finishes empty or times out cleanly.
	_, _ = rv.DiscoverPeers(timeoutCtx)
}

func TestDiscoverAndConnectOnceRespectsMaxConnectedPeersCap(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	bootHost, bootCfg := newTestHost(t, "cap-boot", nil)
	bootDHT, err := NewDHT(bootHost.Libp2pHost(), bootCfg, nil)
	if err != nil {
		t.Fatalf("NewDHT(boot) error = %v", err)
	}
	defer func() { _ = bootDHT.Close() }()
	if err := bootDHT.Bootstrap(ctx); err != nil {
		t.Fatalf("bootDHT.Bootstrap() error = %v", err)
	}

	bootInfos, err := ParseBootstrapPeers([]string{bootHost.FullAddrs()[0]})
	if err != nil {
		t.Fatalf("ParseBootstrapPeers() error = %v", err)
	}

	ns := "/peerforge/test/cap"
	for i := 0; i < 3; i++ {
		h, cfg := newTestHost(t, fmt.Sprintf("cap-peer-%d", i), func(c *config.Config) {
			c.BootstrapPeers = []string{bootHost.FullAddrs()[0]}
			c.DHTMode = "server"
		})
		if _, errs := ConnectBootstrapPeers(ctx, h.Libp2pHost(), bootInfos, 2*time.Second); len(errs) != 0 {
			t.Fatalf("peer %d ConnectBootstrapPeers errs = %v", i, errs)
		}
		d, err := NewDHT(h.Libp2pHost(), cfg, bootInfos)
		if err != nil {
			t.Fatalf("peer %d NewDHT error = %v", i, err)
		}
		defer func() { _ = d.Close() }()
		if err := d.Bootstrap(ctx); err != nil {
			t.Fatalf("peer %d Bootstrap error = %v", i, err)
		}
		rd, err := NewRendezvousService(d.DHT(), h.Libp2pHost(), ns, 200*time.Millisecond, 3*time.Second)
		if err != nil {
			t.Fatalf("peer %d NewRendezvousService error = %v", i, err)
		}
		defer func() { _ = rd.Close() }()
		var advErr error
		for attempt := 0; attempt < 40; attempt++ {
			if _, advErr = rd.AdvertiseOnce(ctx); advErr == nil {
				break
			}
			time.Sleep(50 * time.Millisecond)
		}
		if advErr != nil {
			t.Fatalf("peer %d AdvertiseOnce error = %v", i, advErr)
		}
	}

	clientHost, clientCfg := newTestHost(t, "cap-client", func(c *config.Config) {
		c.BootstrapPeers = []string{bootHost.FullAddrs()[0]}
		c.DHTMode = "client"
	})
	if _, errs := ConnectBootstrapPeers(ctx, clientHost.Libp2pHost(), bootInfos, 2*time.Second); len(errs) != 0 {
		t.Fatalf("client ConnectBootstrapPeers errs = %v", errs)
	}
	clientDHT, err := NewDHT(clientHost.Libp2pHost(), clientCfg, bootInfos)
	if err != nil {
		t.Fatalf("client NewDHT error = %v", err)
	}
	defer func() { _ = clientDHT.Close() }()
	if err := clientDHT.Bootstrap(ctx); err != nil {
		t.Fatalf("client Bootstrap error = %v", err)
	}

	const maxPeers = 2 // 1 bootstrap peer + at most 1 newly dialed peer
	clientRD, err := NewRendezvousService(clientDHT.DHT(), clientHost.Libp2pHost(), ns, 200*time.Millisecond, 3*time.Second)
	if err != nil {
		t.Fatalf("client NewRendezvousService error = %v", err)
	}
	defer func() { _ = clientRD.Close() }()
	clientRD.SetMaxConnectedPeers(maxPeers)

	if _, err := clientRD.DiscoverAndConnectOnce(ctx, 2*time.Second); err != nil {
		t.Fatalf("DiscoverAndConnectOnce() error = %v", err)
	}

	if got := len(clientHost.Libp2pHost().Network().Peers()); got > maxPeers {
		t.Fatalf("connected peers = %d, exceeded MaxConnectedPeers=%d", got, maxPeers)
	}
}
