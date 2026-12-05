package discovery

import (
	"bytes"
	"context"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/libp2p/go-libp2p"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/p2p/protocol/circuitv2/relay"
	ma "github.com/multiformats/go-multiaddr"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
	"github.com/peerforge/p2p-node/internal/transport"
)

func TestThreeNodeCircuitRelayDiscoveryGossipAndGitStream(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()

	// 1. Node R: public relay/bootstrap seed node (advertises a public-classified .internal multiaddr alongside 127.0.0.1 for localhost testing)
	idR, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), "relay.key"))
	if err != nil {
		t.Fatalf("LoadOrCreate(R) error = %v", err)
	}
	cfgR := config.Default()
	cfgR.DHTMode = "server"
	cfgR.Reachability = "public"
	cfgR.EnableRelayService = true
	cfgR.EnableAutoRelay = false
	cfgR.DiscoveryInterval = 200 * time.Millisecond
	cfgR.DiscoveryTimeout = 5 * time.Second

	idOptR, err := idR.Libp2pIdentityOption()
	if err != nil {
		t.Fatalf("Libp2pIdentityOption(R) error = %v", err)
	}
	rawHostR, err := libp2p.New(
		idOptR,
		libp2p.ListenAddrStrings(cfgR.ListenAddrs...),
		libp2p.EnableRelayService(relay.WithResources(relay.DefaultResources())),
		libp2p.EnableNATService(),
		libp2p.ForceReachabilityPublic(),
		libp2p.AddrsFactory(func(addrs []ma.Multiaddr) []ma.Multiaddr {
			out := make([]ma.Multiaddr, 0, len(addrs)*2)
			for _, addr := range addrs {
				out = append(out, addr)
				saddr := addr.String()
				if strings.HasPrefix(saddr, "/ip4/127.0.0.1/") {
					addrNoIP := strings.TrimPrefix(saddr, "/ip4/127.0.0.1")
					out = append(out, ma.StringCast("/dns/libp2p.internal"+addrNoIP))
				}
			}
			return out
		}),
	)
	if err != nil {
		t.Fatalf("libp2p.New(R) error = %v", err)
	}
	defer func() { _ = rawHostR.Close() }()

	dhtR, err := NewDHT(rawHostR, cfgR, nil)
	if err != nil {
		t.Fatalf("NewDHT(R) error = %v", err)
	}
	defer func() { _ = dhtR.Close() }()
	if err := dhtR.Bootstrap(ctx); err != nil {
		t.Fatalf("dhtR.Bootstrap() error = %v", err)
	}
	gossipR, err := NewGossipService(ctx, rawHostR, idR, cfgR)
	if err != nil {
		t.Fatalf("NewGossipService(R) error = %v", err)
	}
	defer func() { _ = gossipR.Close() }()
	repoGossipR, err := NewRepoGossipService(ctx, gossipR.PubSub(), idR, cfgR)
	if err != nil {
		t.Fatalf("NewRepoGossipService(R) error = %v", err)
	}
	defer func() { _ = repoGossipR.Close() }()

	var relayAddr string
	for _, a := range rawHostR.Addrs() {
		if strings.HasPrefix(a.String(), "/ip4/127.0.0.1/") {
			relayAddr = a.String() + "/p2p/" + rawHostR.ID().String()
			break
		}
	}
	if relayAddr == "" {
		t.Fatalf("relay host R missing loopback addr: %v", rawHostR.Addrs())
	}
	bootInfos, err := ParseBootstrapPeers([]string{relayAddr})
	if err != nil {
		t.Fatalf("ParseBootstrapPeers() error = %v", err)
	}

	startPrivateNode := func(name string) (*identity.Identity, *transport.Host, *DHTService, *RendezvousService, *GossipService, *RepoGossipService) {
		id, _, err := identity.LoadOrCreate(filepath.Join(t.TempDir(), name+".key"))
		if err != nil {
			t.Fatalf("LoadOrCreate(%s) error = %v", name, err)
		}
		cfg := config.Default()
		cfg.DHTMode = "client"
		cfg.Reachability = "private"
		cfg.EnableAutoRelay = true
		// Disable DCUtR hole-punching in this test so localhost connections stay relayed (/p2p-circuit, Limited=true)
		// and exercise network.WithAllowLimitedConn on GossipSub and /peerforge/git/1.0.0.
		cfg.EnableHolePunching = false
		cfg.BootstrapPeers = []string{relayAddr}
		cfg.DiscoveryInterval = 200 * time.Millisecond
		cfg.DiscoveryTimeout = 5 * time.Second

		h, err := transport.NewHost(ctx, id, cfg)
		if err != nil {
			t.Fatalf("NewHost(%s) error = %v", name, err)
		}
		if _, errs := ConnectBootstrapPeers(ctx, h.Libp2pHost(), bootInfos, 3*time.Second); len(errs) != 0 {
			t.Fatalf("ConnectBootstrapPeers(%s) errs = %v", name, errs)
		}
		d, err := NewDHT(h.Libp2pHost(), cfg, bootInfos)
		if err != nil {
			t.Fatalf("NewDHT(%s) error = %v", name, err)
		}
		if err := d.Bootstrap(ctx); err != nil {
			t.Fatalf("dht(%s).Bootstrap() error = %v", name, err)
		}
		rd, err := NewRendezvousService(d.DHT(), h.Libp2pHost(), "/peerforge/test/relay", cfg.DiscoveryInterval, cfg.DiscoveryTimeout)
		if err != nil {
			t.Fatalf("NewRendezvousService(%s) error = %v", name, err)
		}
		gs, err := NewGossipService(ctx, h.Libp2pHost(), id, cfg)
		if err != nil {
			t.Fatalf("NewGossipService(%s) error = %v", name, err)
		}
		rgs, err := NewRepoGossipService(ctx, gs.PubSub(), id, cfg)
		if err != nil {
			t.Fatalf("NewRepoGossipService(%s) error = %v", name, err)
		}
		t.Cleanup(func() {
			_ = rgs.Close()
			_ = gs.Close()
			_ = rd.Close()
			_ = d.Close()
			_ = h.Close()
		})
		return id, h, d, rd, gs, rgs
	}

	// 2. Node B and Node C: private/NATed nodes bootstrapped to Node R
	_, hostB, _, rdB, _, repoGossipB := startPrivateNode("node-b")
	_, hostC, _, rdC, _, repoGossipC := startPrivateNode("node-c")

	// Verify B and C reserve relay slots on Node R and obtain /p2p-circuit addresses
	waitForCircuitAddrs := func(name string, h *transport.Host) []ma.Multiaddr {
		deadline := time.Now().Add(10 * time.Second)
		for time.Now().Before(deadline) {
			var circuits []ma.Multiaddr
			for _, a := range h.Addrs() {
				if strings.Contains(a.String(), "/p2p-circuit") {
					circuits = append(circuits, a)
				}
			}
			if len(circuits) > 0 {
				return circuits
			}
			time.Sleep(100 * time.Millisecond)
		}
		t.Fatalf("%s did not obtain /p2p-circuit address in time; addrs=%v", name, h.Addrs())
		return nil
	}

	circuitAddrsB := waitForCircuitAddrs("node-b", hostB)
	_ = waitForCircuitAddrs("node-c", hostC)

	// Advertise B in Rendezvous and verify C discovers B (including its /p2p-circuit address)
	var advErr error
	for attempt := 0; attempt < 40; attempt++ {
		if _, advErr = rdB.AdvertiseOnce(ctx); advErr == nil {
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if advErr != nil {
		t.Fatalf("rdB.AdvertiseOnce() error = %v", advErr)
	}

	var discoveredB *peer.AddrInfo
	deadline := time.Now().Add(8 * time.Second)
	for time.Now().Before(deadline) {
		peers, _ := rdC.DiscoverPeers(ctx)
		for i := range peers {
			if peers[i].ID == hostB.PeerID() {
				discoveredB = &peers[i]
				break
			}
		}
		if discoveredB != nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if discoveredB == nil {
		t.Fatal("node-c did not discover node-b via Rendezvous")
	}

	// Connect C -> B strictly over /p2p-circuit (clear any direct 127.0.0.1 addrs learned via Rendezvous)
	hostC.Libp2pHost().Peerstore().ClearAddrs(hostB.PeerID())
	if err := hostC.Libp2pHost().Connect(ctx, peer.AddrInfo{
		ID:    hostB.PeerID(),
		Addrs: circuitAddrsB,
	}); err != nil {
		t.Fatalf("relayed Connect(C -> B) error = %v", err)
	}

	conns := hostC.Libp2pHost().Network().ConnsToPeer(hostB.PeerID())
	if len(conns) == 0 {
		t.Fatal("expected at least one connection from C to B")
	}
	hasRelayedConn := false
	for _, c := range conns {
		if strings.Contains(c.RemoteMultiaddr().String(), "/p2p-circuit") || c.Stat().Limited {
			hasRelayedConn = true
			break
		}
	}
	if !hasRelayedConn {
		t.Fatalf("expected /p2p-circuit or limited connection between C and B, got %v", conns[0].RemoteMultiaddr())
	}

	// 3. Verify GossipSub announcements work across the relayed topology
	chC, unsubC := repoGossipC.Subscribe()
	defer unsubC()
	time.Sleep(300 * time.Millisecond)

	rid := "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
	digest := "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
	if err := repoGossipB.Publish(ctx, rid, digest); err != nil {
		t.Fatalf("repoGossipB.Publish() error = %v", err)
	}
	select {
	case ev := <-chC:
		if ev.RID != rid || ev.RefsDigest != digest {
			t.Fatalf("unexpected relayed GossipSub event: %+v", ev)
		}
	case <-time.After(8 * time.Second):
		t.Fatal("timed out waiting for relayed GossipSub announcement on node-c")
	}

	// 4. Verify /peerforge/git/1.0.0 stream transfer succeeds over the relayed (limited) connection
	wantSigRef := []byte(`{"version":1,"rid":"cccc"}`)
	wantPack := []byte("PACK\x00\x00\x00\x02relayed-pack-payload")

	_ = transport.NewGitStreamService(hostB.Libp2pHost(), 5*time.Second, 16*1024*1024, func(
		_ context.Context,
		requester peer.ID,
		_ transport.GitPackRequest,
		sendHeader func([]byte) error,
		sendChunk func([]byte) error,
	) error {
		if requester != hostC.PeerID() {
			t.Errorf("unexpected requester %s, want %s", requester, hostC.PeerID())
		}
		if err := sendHeader(wantSigRef); err != nil {
			return err
		}
		return sendChunk(wantPack)
	})
	gitClientC := transport.NewGitStreamService(hostC.Libp2pHost(), 5*time.Second, 16*1024*1024, nil)

	var gotSigRef []byte
	var gotPack bytes.Buffer
	if err := gitClientC.FetchGitPackStream(
		network.WithAllowLimitedConn(ctx, "test-relayed-git"),
		hostB.PeerID(),
		transport.GitPackRequest{RID: rid},
		func(sigRef []byte) error {
			gotSigRef = append([]byte(nil), sigRef...)
			return nil
		},
		func(chunk []byte) error {
			_, werr := gotPack.Write(chunk)
			return werr
		},
	); err != nil {
		t.Fatalf("relayed FetchGitPackStream() error = %v", err)
	}
	if !bytes.Equal(gotSigRef, wantSigRef) || !bytes.Equal(gotPack.Bytes(), wantPack) {
		t.Fatalf("relayed pack mismatch: sigref=%q pack=%q", string(gotSigRef), gotPack.String())
	}
}
