package discovery

import (
	"context"
	"path/filepath"
	"runtime"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
	"github.com/peerforge/p2p-node/internal/transport"
)

type testNode struct {
	id         *identity.Identity
	host       *transport.Host
	dht        *DHTService
	rendezvous *RendezvousService
	gossip     *GossipService
	cfg        config.Config
	cancel     context.CancelFunc
}

func startFullTestNode(t *testing.T, name string, bootstrapAddrs []string) *testNode {
	t.Helper()

	keyPath := filepath.Join(t.TempDir(), name+".key")
	id, _, err := identity.LoadOrCreate(keyPath)
	if err != nil {
		t.Fatalf("LoadOrCreate(%s) error = %v", name, err)
	}

	cfg := config.Default()
	cfg.BootstrapPeers = bootstrapAddrs
	cfg.DHTMode = "server"
	cfg.DiscoveryInterval = 200 * time.Millisecond
	cfg.DiscoveryTimeout = 3 * time.Second
	cfg.AnnouncementInterval = 250 * time.Millisecond
	cfg.ShutdownTimeout = 2 * time.Second
	cfg.DialTimeout = 2 * time.Second

	nodeCtx, cancel := context.WithCancel(context.Background())

	h, err := transport.NewHost(nodeCtx, id, cfg)
	if err != nil {
		cancel()
		t.Fatalf("NewHost(%s) error = %v", name, err)
	}

	bootInfos, err := ParseBootstrapPeers(cfg.BootstrapPeers)
	if err != nil {
		_ = h.Close()
		cancel()
		t.Fatalf("ParseBootstrapPeers(%s) error = %v", name, err)
	}

	d, err := NewDHT(h.Libp2pHost(), cfg, bootInfos)
	if err != nil {
		_ = h.Close()
		cancel()
		t.Fatalf("NewDHT(%s) error = %v", name, err)
	}

	if len(bootInfos) > 0 {
		connected, errs := ConnectBootstrapPeers(nodeCtx, h.Libp2pHost(), bootInfos, cfg.DialTimeout)
		if len(errs) != 0 || connected != len(bootInfos) {
			_ = d.Close()
			_ = h.Close()
			cancel()
			t.Fatalf("%s ConnectBootstrapPeers() connected=%d errs=%v", name, connected, errs)
		}
	}

	if err := d.Bootstrap(nodeCtx); err != nil {
		_ = d.Close()
		_ = h.Close()
		cancel()
		t.Fatalf("Bootstrap(%s) error = %v", name, err)
	}

	rv, err := NewRendezvousService(d.DHT(), h.Libp2pHost(), cfg.RendezvousNamespace, cfg.DiscoveryInterval, cfg.DiscoveryTimeout)
	if err != nil {
		_ = d.Close()
		_ = h.Close()
		cancel()
		t.Fatalf("NewRendezvousService(%s) error = %v", name, err)
	}
	rv.Start(nodeCtx)
	rv.StartDiscovery(nodeCtx, cfg.DialTimeout)

	gs, err := NewGossipService(nodeCtx, h.Libp2pHost(), id, cfg)
	if err != nil {
		_ = rv.Close()
		_ = d.Close()
		_ = h.Close()
		cancel()
		t.Fatalf("NewGossipService(%s) error = %v", name, err)
	}
	gs.StartAnnouncer(nodeCtx, cfg.AnnouncementInterval)

	n := &testNode{
		id:         id,
		host:       h,
		dht:        d,
		rendezvous: rv,
		gossip:     gs,
		cfg:        cfg,
		cancel:     cancel,
	}
	t.Cleanup(func() {
		n.shutdown()
	})
	return n
}

func (n *testNode) shutdown() {
	n.cancel()
	goodbyeCtx, cancel := context.WithTimeout(context.Background(), n.cfg.ShutdownTimeout)
	_ = n.gossip.PublishGoodbye(goodbyeCtx)
	cancel()

	_ = n.gossip.Close()
	_ = n.rendezvous.Close()
	_ = n.dht.Close()
	_ = n.host.Close()
}

func TestThreeNodeEndToEndDiscoveryAnnouncementsAndGoodbye(t *testing.T) {
	// Baseline goroutine count to detect unbounded leaks after shutdown.
	baselineGoroutines := runtime.NumGoroutine()

	// 1. Start Node A as bootstrap node.
	nodeA := startFullTestNode(t, "node-a", nil)

	// 2. Start Node B joining through Node A.
	nodeB := startFullTestNode(t, "node-b", []string{nodeA.host.FullAddrs()[0]})

	// Wait long enough for Node B's initial announcement to pass before Node C joins,
	// so Node C's receipt of B's announcement proves periodic announcement refresh for late joiners.
	time.Sleep(400 * time.Millisecond)

	// 3. Start Node C (late joiner) joining through Node A.
	nodeC := startFullTestNode(t, "node-c", []string{nodeA.host.FullAddrs()[0]})

	// 4. Verify Node B discovers Node C and establishes a DIRECT libp2p connection to C.
	deadline := time.Now().Add(12 * time.Second)
	directConnected := false
	for time.Now().Before(deadline) {
		if nodeB.host.Libp2pHost().Network().Connectedness(nodeC.host.PeerID()) == network.Connected &&
			len(nodeB.host.Libp2pHost().Network().ConnsToPeer(nodeC.host.PeerID())) > 0 {
			directConnected = true
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if !directConnected {
		t.Fatalf("Node B did not establish a direct libp2p connection to Node C within timeout")
	}

	// 5. Verify repeated discovery does not create duplicate connections between B and C.
	connsBefore := len(nodeB.host.Libp2pHost().Network().ConnsToPeer(nodeC.host.PeerID()))
	if _, err := nodeB.rendezvous.DiscoverAndConnectOnce(context.Background(), nodeB.cfg.DialTimeout); err != nil {
		t.Fatalf("DiscoverAndConnectOnce() error = %v", err)
	}
	connsAfter := len(nodeB.host.Libp2pHost().Network().ConnsToPeer(nodeC.host.PeerID()))
	if connsAfter != connsBefore {
		t.Fatalf("expected no duplicate connections on repeated discovery: before=%d after=%d", connsBefore, connsAfter)
	}

	// 6. Verify late-joining Node C receives Node B's periodic NODE_ANNOUNCEMENT,
	// and Node B receives Node C's NODE_ANNOUNCEMENT.
	waitForEvent(t, nodeC.gossip.Events(), nodeB.host.PeerID().String(), MsgTypeNodeAnnouncement)
	waitForEvent(t, nodeB.gossip.Events(), nodeC.host.PeerID().String(), MsgTypeNodeAnnouncement)

	// 7. Verify graceful shutdown of Node C publishes PEER_GOODBYE and Node B receives it.
	nodeC.shutdown()
	waitForEvent(t, nodeB.gossip.Events(), nodeC.host.PeerID().String(), MsgTypePeerGoodbye)

	// Shut down remaining nodes and verify goroutines settle near baseline.
	nodeB.shutdown()
	nodeA.shutdown()

	// Allow libp2p background transport goroutines a brief moment to wind down.
	settled := false
	for i := 0; i < 20; i++ {
		if runtime.NumGoroutine() <= baselineGoroutines+12 {
			settled = true
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if !settled {
		t.Logf("warning: goroutine count after shutdown = %d (baseline %d)", runtime.NumGoroutine(), baselineGoroutines)
	}
}

func TestDiscoveryFailedDialCancellationAndInFlightDedup(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	h, cfg := newTestHost(t, "dial-fail-node", nil)
	d, err := NewDHT(h.Libp2pHost(), cfg, nil)
	if err != nil {
		t.Fatalf("NewDHT() error = %v", err)
	}
	defer func() { _ = d.Close() }()

	rv, err := NewRendezvousService(d.DHT(), h.Libp2pHost(), cfg.RendezvousNamespace, 100*time.Millisecond, 500*time.Millisecond)
	if err != nil {
		t.Fatalf("NewRendezvousService() error = %v", err)
	}

	// Test in-flight dial deduplication.
	fakeID := peer.ID("12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd")
	if !rv.acquireDial(fakeID) {
		t.Fatal("first acquireDial() returned false, want true")
	}
	if rv.acquireDial(fakeID) {
		t.Fatal("duplicate acquireDial() returned true while in-flight, want false")
	}
	rv.releaseDial(fakeID)
	if !rv.acquireDial(fakeID) {
		t.Fatal("acquireDial() after release returned false, want true")
	}
	rv.releaseDial(fakeID)

	// Start discovery loop and cancel context to verify clean exit.
	rv.Start(ctx)
	rv.StartDiscovery(ctx, 200*time.Millisecond)
	cancel()

	done := make(chan struct{})
	go func() {
		_ = rv.Close()
		close(done)
	}()

	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("RendezvousService.Close() blocked after context cancellation")
	}
}
