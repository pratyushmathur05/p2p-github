package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"os"
	"os/signal"
	"syscall"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/discovery"
	"github.com/peerforge/p2p-node/internal/grpcserver"
	"github.com/peerforge/p2p-node/internal/identity"
	"github.com/peerforge/p2p-node/internal/transport"
)

type cliOptions struct {
	cfg        config.Config
	connectTo  string
	listenOnly bool
}

func main() {
	defaults := config.Default()
	keyPathFlag := flag.String("key-path", "", "path to the node Ed25519 identity key file")
	listenFlag := flag.String("listen", config.DefaultListenAddr, "comma-separated libp2p listen multiaddresses")
	bootstrapFlag := flag.String("bootstrap", "", "comma-separated bootstrap peer multiaddresses (/ip4/.../tcp/.../p2p/<peerID>)")
	dhtModeFlag := flag.String("dht-mode", defaults.DHTMode, "Kademlia DHT mode: auto, client, server, or auto-server")
	rendezvousFlag := flag.String("rendezvous", defaults.RendezvousNamespace, "rendezvous discovery namespace")
	topicFlag := flag.String("topic", defaults.NodeAnnouncementTopic, "GossipSub node announcement topic")
	repoTopicFlag := flag.String("repo-topic", defaults.RepoAnnouncementTopic, "GossipSub repository announcement topic")
	grpcAddrFlag := flag.String("grpc-addr", defaults.GRPCAddr, "loopback address for local gRPC bridge (e.g. 127.0.0.1:9090)")
	gitBackendAddrFlag := flag.String("git-backend-addr", defaults.GitBackendAddr, "loopback address of Java GitTransferBackend gRPC server (empty to disable serving)")
	discoveryIntervalFlag := flag.Duration("discovery-interval", defaults.DiscoveryInterval, "rendezvous advertisement and discovery interval")
	discoveryTimeoutFlag := flag.Duration("discovery-timeout", defaults.DiscoveryTimeout, "DHT bootstrap and discovery timeout")
	announcementIntervalFlag := flag.Duration("announcement-interval", defaults.AnnouncementInterval, "periodic GossipSub node announcement interval")
	shutdownTimeoutFlag := flag.Duration("shutdown-timeout", defaults.ShutdownTimeout, "graceful shutdown timeout for goodbye announcement")
	connectFlag := flag.String("connect", "", "optional target peer multiaddress (/ip4/.../tcp/.../p2p/<peerID>) to ping and exit")
	dialTimeoutFlag := flag.Duration("dial-timeout", defaults.DialTimeout, "peer connection dial timeout")
	streamTimeoutFlag := flag.Duration("stream-timeout", defaults.StreamTimeout, "ping/pong stream timeout")
	maxGitPackSizeFlag := flag.Int("max-git-pack-size", defaults.GitStreamMaxSize, "maximum total Git packfile size in bytes")
	maxPeersFlag := flag.Int("max-peers", defaults.MaxConnectedPeers, "maximum number of connected libp2p peers")
	enableRelayServiceFlag := flag.Bool("enable-relay-service", defaults.EnableRelayService, "run a Circuit Relay v2 server for NATed peers")
	enableAutoRelayFlag := flag.Bool("enable-auto-relay", defaults.EnableAutoRelay, "enable AutoRelay to obtain /p2p-circuit addresses when behind NAT")
	enableHolePunchingFlag := flag.Bool("enable-hole-punching", defaults.EnableHolePunching, "enable DCUtR hole-punching for direct NAT traversal")
	relayPeersFlag := flag.String("relay-peers", "", "comma-separated static relay multiaddresses (defaults to --bootstrap peers if empty)")
	reachabilityFlag := flag.String("reachability", defaults.Reachability, "AutoNAT reachability mode: auto, public, or private")
	flag.Parse()

	cfg := defaults
	cfg.KeyPath = *keyPathFlag
	cfg.ListenAddrs = config.ParseListenAddrs(*listenFlag)
	cfg.BootstrapPeers = config.ParseBootstrapPeers(*bootstrapFlag)
	cfg.DHTMode = *dhtModeFlag
	cfg.RendezvousNamespace = *rendezvousFlag
	cfg.NodeAnnouncementTopic = *topicFlag
	cfg.RepoAnnouncementTopic = *repoTopicFlag
	cfg.GRPCAddr = *grpcAddrFlag
	cfg.GitBackendAddr = *gitBackendAddrFlag
	cfg.DiscoveryInterval = *discoveryIntervalFlag
	cfg.DiscoveryTimeout = *discoveryTimeoutFlag
	cfg.AnnouncementInterval = *announcementIntervalFlag
	cfg.ShutdownTimeout = *shutdownTimeoutFlag
	cfg.DialTimeout = *dialTimeoutFlag
	cfg.StreamTimeout = *streamTimeoutFlag
	cfg.GitStreamMaxSize = *maxGitPackSizeFlag
	cfg.MaxConnectedPeers = *maxPeersFlag
	cfg.EnableRelayService = *enableRelayServiceFlag
	cfg.EnableAutoRelay = *enableAutoRelayFlag
	cfg.EnableHolePunching = *enableHolePunchingFlag
	cfg.RelayPeers = config.ParseBootstrapPeers(*relayPeersFlag)
	cfg.Reachability = *reachabilityFlag

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	opts := cliOptions{
		cfg:       cfg,
		connectTo: *connectFlag,
	}
	if err := run(ctx, opts, os.Stdout); err != nil {
		fmt.Fprintf(os.Stderr, "Error: %v\n", err)
		os.Exit(1)
	}
}

func run(ctx context.Context, opts cliOptions, out io.Writer) error {
	keyPath := opts.cfg.KeyPath
	if keyPath == "" {
		var err error
		keyPath, err = identity.DefaultKeyPath()
		if err != nil {
			return err
		}
	}

	fmt.Fprintln(out, "PeerForge Node")
	fmt.Fprintln(out, "-----------------------------")

	// 1. Load persisted identity.
	id, created, err := identity.LoadOrCreate(keyPath)
	if err != nil {
		return fmt.Errorf("identity initialization failed: %w", err)
	}

	if created {
		pubKeyStr, err := id.PublicKeyString()
		if err != nil {
			return fmt.Errorf("format public key: %w", err)
		}
		fmt.Fprintln(out, "Initializing new peer identity...")
		fmt.Fprintln(out)
		fmt.Fprintf(out, "Peer ID: %s\n", id.PeerID().String())
		fmt.Fprintf(out, "Public Key: %s\n", pubKeyStr)
		fmt.Fprintln(out, "Identity saved successfully.")
		fmt.Fprintln(out)
		fmt.Fprintln(out, "Node identity initialized.")
	} else {
		fmt.Fprintln(out, "Loading existing peer identity...")
		fmt.Fprintln(out)
		fmt.Fprintf(out, "Peer ID: %s\n", id.PeerID().String())
		fmt.Fprintln(out)
		fmt.Fprintln(out, "Node identity loaded successfully.")
	}

	// 2. Create the libp2p host.
	host, err := transport.NewHost(ctx, id, opts.cfg)
	if err != nil {
		return fmt.Errorf("start libp2p host: %w", err)
	}
	defer func() {
		_ = host.Close()
	}()

	fmt.Fprintln(out, "Listening on:")
	for _, addr := range host.FullAddrs() {
		fmt.Fprintf(out, "  %s\n", addr)
	}

	if opts.connectTo != "" {
		targetID, err := host.Connect(ctx, opts.connectTo)
		if err != nil {
			return fmt.Errorf("connect failed: %w", err)
		}
		res, err := host.Ping(ctx, targetID)
		if err != nil {
			return fmt.Errorf("ping failed: %w", err)
		}
		fmt.Fprintf(out, "Pong verified from %s (rtt=%s, security=%s)\n", res.RemotePeerID, res.RTT, res.SecurityProtocol)
		return nil
	}

	if opts.listenOnly {
		return nil
	}

	// 3. Initialize the DHT.
	bootstrapInfos, err := discovery.ParseBootstrapPeers(opts.cfg.BootstrapPeers)
	if err != nil {
		return fmt.Errorf("parse bootstrap peers: %w", err)
	}
	dhtSvc, err := discovery.NewDHT(host.Libp2pHost(), opts.cfg, bootstrapInfos)
	if err != nil {
		return fmt.Errorf("initialize DHT: %w", err)
	}
	defer func() {
		_ = dhtSvc.Close()
	}()

	// 4. Connect to configured bootstrap peers (best-effort; temporary failures are non-fatal).
	if len(bootstrapInfos) > 0 {
		connected, errs := discovery.ConnectBootstrapPeers(ctx, host.Libp2pHost(), bootstrapInfos, opts.cfg.DialTimeout)
		fmt.Fprintf(out, "Bootstrap peers connected: %d/%d\n", connected, len(bootstrapInfos))
		for _, bErr := range errs {
			fmt.Fprintf(out, "Bootstrap warning: %v\n", bErr)
		}
	}

	// 5. Bootstrap the DHT.
	if err := dhtSvc.Bootstrap(ctx); err != nil {
		return fmt.Errorf("bootstrap DHT: %w", err)
	}

	// 6. Start rendezvous advertisement and periodic peer discovery/dialing.
	rendezvousSvc, err := discovery.NewRendezvousService(
		dhtSvc.DHT(),
		host.Libp2pHost(),
		opts.cfg.RendezvousNamespace,
		opts.cfg.DiscoveryInterval,
		opts.cfg.DiscoveryTimeout,
	)
	if err != nil {
		return fmt.Errorf("initialize rendezvous discovery: %w", err)
	}
	rendezvousSvc.SetMaxConnectedPeers(opts.cfg.MaxConnectedPeers)
	defer func() {
		_ = rendezvousSvc.Close()
	}()
	rendezvousSvc.Start(ctx)
	rendezvousSvc.StartDiscovery(ctx, opts.cfg.DialTimeout)

	// 7 & 8. Initialize GossipSub and subscribe to the node announcement topic.
	gossipSvc, err := discovery.NewGossipService(ctx, host.Libp2pHost(), id, opts.cfg)
	if err != nil {
		return fmt.Errorf("initialize GossipSub: %w", err)
	}
	defer func() {
		_ = gossipSvc.Close()
	}()

	// 9. Publish initial and periodic signed node announcements.
	gossipSvc.StartAnnouncer(ctx, opts.cfg.AnnouncementInterval)

	// 9b. Attach repository announcement GossipSub topic, /peerforge/git/1.0.0 stream relay, and local gRPC bridge.
	repoGossipSvc, err := discovery.NewRepoGossipService(ctx, gossipSvc.PubSub(), id, opts.cfg)
	if err != nil {
		return fmt.Errorf("initialize repository GossipSub: %w", err)
	}
	defer func() {
		_ = repoGossipSvc.Close()
	}()

	gitProvider, closeGitProvider, err := grpcserver.NewGRPCGitPackProvider(
		opts.cfg.GitBackendAddr,
		opts.cfg.GitStreamTimeout,
		opts.cfg.GitStreamMaxSize,
	)
	if err != nil {
		return fmt.Errorf("initialize git backend gRPC client: %w", err)
	}
	defer closeGitProvider()

	gitStreamSvc := transport.NewGitStreamService(
		host.Libp2pHost(),
		opts.cfg.GitStreamTimeout,
		opts.cfg.GitStreamMaxSize,
		gitProvider,
	)

	grpcSrv, err := grpcserver.Start(opts.cfg, id, host, repoGossipSvc, gitStreamSvc)
	if err != nil {
		return fmt.Errorf("start local gRPC bridge: %w", err)
	}
	defer grpcSrv.Close()
	fmt.Fprintf(out, "gRPC bridge listening on: %s\n", grpcSrv.Addr())

	// 10. Run until shutdown, logging validated peer announcements.
	fmt.Fprintln(out, "Node running. Press Ctrl+C to stop.")
	for {
		select {
		case <-ctx.Done():
			fmt.Fprintln(out, "Shutting down...")
			// 11. Publish a best-effort goodbye message using a fresh bounded context
			// before closing GossipSub, rendezvous, DHT, and the host.
			goodbyeCtx, cancel := context.WithTimeout(context.Background(), opts.cfg.ShutdownTimeout)
			_ = gossipSvc.PublishGoodbye(goodbyeCtx)
			cancel()
			return nil
		case ev, ok := <-gossipSvc.Events():
			if !ok {
				return nil
			}
			if ev.SenderPeerID != id.PeerID().String() {
				fmt.Fprintf(out, "Gossip event: %s from %s\n", ev.Type, ev.SenderPeerID)
			}
		}
	}
}
