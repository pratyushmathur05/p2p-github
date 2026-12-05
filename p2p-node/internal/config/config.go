package config

import (
	"errors"
	"fmt"
	"net"
	"strings"
	"time"

	"github.com/libp2p/go-libp2p/core/peer"
	ma "github.com/multiformats/go-multiaddr"
)

const (
	// DefaultListenAddr binds to an ephemeral TCP port on loopback by default.
	DefaultListenAddr     = "/ip4/127.0.0.1/tcp/0"
	DefaultDialTimeout    = 10 * time.Second
	DefaultStreamTimeout  = 10 * time.Second
	DefaultMaxMessageSize = 16 * 1024 // 16 KiB

	DefaultDHTMode               = "auto"
	DefaultRendezvousNamespace   = "/peerforge/v1/peers"
	DefaultDiscoveryInterval     = 30 * time.Second
	DefaultDiscoveryTimeout      = 15 * time.Second
	DefaultAnnouncementInterval  = 60 * time.Second
	DefaultShutdownTimeout       = 3 * time.Second
	DefaultNodeAnnouncementTopic = "/peerforge/v1/nodes"
	DefaultRepoAnnouncementTopic = "/peerforge/v1/repositories"
	DefaultGRPCAddr              = "127.0.0.1:9090"
	DefaultGitBackendAddr        = "127.0.0.1:9091"
	DefaultGitStreamTimeout      = 30 * time.Second
	DefaultGitStreamMaxSize      = 256 * 1024 * 1024 // 256 MiB
	DefaultMaxConnectedPeers     = 50
	DefaultEnableRelayService    = false
	DefaultEnableAutoRelay       = true
	DefaultEnableHolePunching    = true
	DefaultReachability          = "auto"
)

var (
	// ErrInvalidConfig indicates that one or more node configuration fields are invalid.
	ErrInvalidConfig = errors.New("invalid node configuration")
)

// Config holds node runtime and networking configuration, kept separate from transport logic.
type Config struct {
	KeyPath        string
	ListenAddrs    []string
	DialTimeout    time.Duration
	StreamTimeout  time.Duration
	MaxMessageSize int

	BootstrapPeers        []string
	DHTMode               string
	RendezvousNamespace   string
	DiscoveryInterval     time.Duration
	DiscoveryTimeout      time.Duration
	AnnouncementInterval  time.Duration
	ShutdownTimeout       time.Duration
	NodeAnnouncementTopic string
	RepoAnnouncementTopic string
	GRPCAddr              string
	GitBackendAddr        string
	GitStreamTimeout      time.Duration
	GitStreamMaxSize      int
	MaxConnectedPeers     int
	EnableRelayService    bool
	EnableAutoRelay       bool
	EnableHolePunching    bool
	RelayPeers            []string
	Reachability          string
}

// Default returns a Config populated with safe local-first defaults.
func Default() Config {
	return Config{
		ListenAddrs:           []string{DefaultListenAddr},
		DialTimeout:           DefaultDialTimeout,
		StreamTimeout:         DefaultStreamTimeout,
		MaxMessageSize:        DefaultMaxMessageSize,
		DHTMode:               DefaultDHTMode,
		RendezvousNamespace:   DefaultRendezvousNamespace,
		DiscoveryInterval:     DefaultDiscoveryInterval,
		DiscoveryTimeout:      DefaultDiscoveryTimeout,
		AnnouncementInterval:  DefaultAnnouncementInterval,
		ShutdownTimeout:       DefaultShutdownTimeout,
		NodeAnnouncementTopic: DefaultNodeAnnouncementTopic,
		RepoAnnouncementTopic: DefaultRepoAnnouncementTopic,
		GRPCAddr:              DefaultGRPCAddr,
		GitBackendAddr:        DefaultGitBackendAddr,
		GitStreamTimeout:      DefaultGitStreamTimeout,
		GitStreamMaxSize:      DefaultGitStreamMaxSize,
		MaxConnectedPeers:     DefaultMaxConnectedPeers,
		EnableRelayService:    DefaultEnableRelayService,
		EnableAutoRelay:       DefaultEnableAutoRelay,
		EnableHolePunching:    DefaultEnableHolePunching,
		Reachability:          DefaultReachability,
	}
}

// ParseListenAddrs splits a comma-separated list of multiaddrs into trimmed non-empty strings.
func ParseListenAddrs(raw string) []string {
	return parseCommaList(raw)
}

// ParseBootstrapPeers splits a comma-separated list of bootstrap peer multiaddrs into trimmed non-empty strings.
func ParseBootstrapPeers(raw string) []string {
	return parseCommaList(raw)
}

func parseCommaList(raw string) []string {
	if strings.TrimSpace(raw) == "" {
		return nil
	}
	parts := strings.Split(raw, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		trimmed := strings.TrimSpace(p)
		if trimmed != "" {
			out = append(out, trimmed)
		}
	}
	return out
}

// Validate checks that all configuration values are present and syntactically valid.
func (c Config) Validate() error {
	if len(c.ListenAddrs) == 0 {
		return fmt.Errorf("%w: at least one listen address is required", ErrInvalidConfig)
	}
	for i, addr := range c.ListenAddrs {
		if strings.TrimSpace(addr) == "" {
			return fmt.Errorf("%w: listen address at index %d is empty", ErrInvalidConfig, i)
		}
		if _, err := ma.NewMultiaddr(addr); err != nil {
			return fmt.Errorf("%w: invalid listen multiaddr %q: %v", ErrInvalidConfig, addr, err)
		}
	}
	if c.DialTimeout <= 0 {
		return fmt.Errorf("%w: dial timeout must be positive", ErrInvalidConfig)
	}
	if c.StreamTimeout <= 0 {
		return fmt.Errorf("%w: stream timeout must be positive", ErrInvalidConfig)
	}
	if c.MaxMessageSize <= 0 {
		return fmt.Errorf("%w: max message size must be positive", ErrInvalidConfig)
	}

	for i, bp := range c.BootstrapPeers {
		if strings.TrimSpace(bp) == "" {
			return fmt.Errorf("%w: bootstrap peer at index %d is empty", ErrInvalidConfig, i)
		}
		info, err := peer.AddrInfoFromString(bp)
		if err != nil || info.ID == "" {
			return fmt.Errorf("%w: invalid bootstrap peer multiaddr %q (must include /p2p/<peerID>)", ErrInvalidConfig, bp)
		}
	}

	switch c.DHTMode {
	case "auto", "client", "server", "auto-server":
	default:
		return fmt.Errorf("%w: invalid DHT mode %q (expected auto, client, server, or auto-server)", ErrInvalidConfig, c.DHTMode)
	}

	if strings.TrimSpace(c.RendezvousNamespace) == "" {
		return fmt.Errorf("%w: rendezvous namespace is required", ErrInvalidConfig)
	}
	if c.DiscoveryInterval <= 0 {
		return fmt.Errorf("%w: discovery interval must be positive", ErrInvalidConfig)
	}
	if c.DiscoveryTimeout <= 0 {
		return fmt.Errorf("%w: discovery timeout must be positive", ErrInvalidConfig)
	}
	if c.AnnouncementInterval <= 0 {
		return fmt.Errorf("%w: announcement interval must be positive", ErrInvalidConfig)
	}
	if c.ShutdownTimeout <= 0 {
		return fmt.Errorf("%w: shutdown timeout must be positive", ErrInvalidConfig)
	}
	if strings.TrimSpace(c.NodeAnnouncementTopic) == "" {
		return fmt.Errorf("%w: node announcement topic is required", ErrInvalidConfig)
	}
	if strings.TrimSpace(c.RepoAnnouncementTopic) == "" {
		return fmt.Errorf("%w: repository announcement topic is required", ErrInvalidConfig)
	}
	if err := validateLoopbackAddr("gRPC address", c.GRPCAddr); err != nil {
		return err
	}
	if strings.TrimSpace(c.GitBackendAddr) != "" {
		if err := validateLoopbackAddr("git backend address", c.GitBackendAddr); err != nil {
			return err
		}
	}
	if c.GitStreamTimeout <= 0 {
		return fmt.Errorf("%w: git stream timeout must be positive", ErrInvalidConfig)
	}
	if c.GitStreamMaxSize <= 0 {
		return fmt.Errorf("%w: git stream max size must be positive", ErrInvalidConfig)
	}
	if c.MaxConnectedPeers < 1 {
		return fmt.Errorf("%w: max connected peers must be at least 1", ErrInvalidConfig)
	}
	for i, rp := range c.RelayPeers {
		if strings.TrimSpace(rp) == "" {
			return fmt.Errorf("%w: relay peer at index %d is empty", ErrInvalidConfig, i)
		}
		info, err := peer.AddrInfoFromString(rp)
		if err != nil || info.ID == "" {
			return fmt.Errorf("%w: invalid relay peer multiaddr %q (must include /p2p/<peerID>)", ErrInvalidConfig, rp)
		}
	}
	switch c.Reachability {
	case "auto", "public", "private":
	default:
		return fmt.Errorf("%w: invalid reachability %q (expected auto, public, or private)", ErrInvalidConfig, c.Reachability)
	}
	return nil
}

func validateLoopbackAddr(label, addr string) error {
	host, _, err := net.SplitHostPort(strings.TrimSpace(addr))
	if err != nil {
		return fmt.Errorf("%w: invalid %s %q: %v", ErrInvalidConfig, label, addr, err)
	}
	if host == "localhost" {
		return nil
	}
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return fmt.Errorf("%w: %s %q must bind strictly to loopback (127.0.0.1 or ::1)", ErrInvalidConfig, label, addr)
	}
	return nil
}
