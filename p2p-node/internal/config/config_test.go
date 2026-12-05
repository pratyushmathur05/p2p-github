package config

import (
	"errors"
	"testing"
	"time"
)

const validTestBootstrapPeer = "/ip4/127.0.0.1/tcp/4001/p2p/12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd"

func TestDefaultConfigIsValid(t *testing.T) {
	cfg := Default()
	if err := cfg.Validate(); err != nil {
		t.Fatalf("Default().Validate() error = %v", err)
	}
	if len(cfg.ListenAddrs) != 1 || cfg.ListenAddrs[0] != DefaultListenAddr {
		t.Fatalf("unexpected default ListenAddrs: %v", cfg.ListenAddrs)
	}
	if cfg.DHTMode != DefaultDHTMode {
		t.Fatalf("unexpected default DHTMode: %q", cfg.DHTMode)
	}
	if cfg.RendezvousNamespace != DefaultRendezvousNamespace {
		t.Fatalf("unexpected default RendezvousNamespace: %q", cfg.RendezvousNamespace)
	}
	if cfg.NodeAnnouncementTopic != DefaultNodeAnnouncementTopic {
		t.Fatalf("unexpected default NodeAnnouncementTopic: %q", cfg.NodeAnnouncementTopic)
	}
	if cfg.MaxConnectedPeers != DefaultMaxConnectedPeers {
		t.Fatalf("unexpected default MaxConnectedPeers: %d", cfg.MaxConnectedPeers)
	}
	if cfg.EnableRelayService != DefaultEnableRelayService {
		t.Fatalf("unexpected default EnableRelayService: %v", cfg.EnableRelayService)
	}
	if cfg.EnableAutoRelay != DefaultEnableAutoRelay {
		t.Fatalf("unexpected default EnableAutoRelay: %v", cfg.EnableAutoRelay)
	}
	if cfg.EnableHolePunching != DefaultEnableHolePunching {
		t.Fatalf("unexpected default EnableHolePunching: %v", cfg.EnableHolePunching)
	}
	if cfg.Reachability != DefaultReachability {
		t.Fatalf("unexpected default Reachability: %q", cfg.Reachability)
	}
}

func TestConfigValidation(t *testing.T) {
	tests := []struct {
		name    string
		mutate  func(*Config)
		wantErr bool
	}{
		{
			name:    "valid multiple listen addrs",
			mutate:  func(c *Config) { c.ListenAddrs = []string{"/ip4/127.0.0.1/tcp/0", "/ip6/::1/tcp/0"} },
			wantErr: false,
		},
		{
			name:    "valid bootstrap peer and server mode",
			mutate:  func(c *Config) { c.BootstrapPeers = []string{validTestBootstrapPeer}; c.DHTMode = "server" },
			wantErr: false,
		},
		{
			name:    "empty listen addrs",
			mutate:  func(c *Config) { c.ListenAddrs = nil },
			wantErr: true,
		},
		{
			name:    "invalid multiaddr",
			mutate:  func(c *Config) { c.ListenAddrs = []string{"127.0.0.1:9000"} },
			wantErr: true,
		},
		{
			name:    "empty string in listen addrs",
			mutate:  func(c *Config) { c.ListenAddrs = []string{"  "} },
			wantErr: true,
		},
		{
			name:    "non-positive dial timeout",
			mutate:  func(c *Config) { c.DialTimeout = 0 },
			wantErr: true,
		},
		{
			name:    "non-positive stream timeout",
			mutate:  func(c *Config) { c.StreamTimeout = -time.Second },
			wantErr: true,
		},
		{
			name:    "non-positive max message size",
			mutate:  func(c *Config) { c.MaxMessageSize = 0 },
			wantErr: true,
		},
		{
			name:    "invalid bootstrap peer without p2p",
			mutate:  func(c *Config) { c.BootstrapPeers = []string{"/ip4/127.0.0.1/tcp/4001"} },
			wantErr: true,
		},
		{
			name:    "invalid bootstrap peer multiaddr",
			mutate:  func(c *Config) { c.BootstrapPeers = []string{"not-a-multiaddr"} },
			wantErr: true,
		},
		{
			name:    "invalid DHT mode",
			mutate:  func(c *Config) { c.DHTMode = "invalid" },
			wantErr: true,
		},
		{
			name:    "zero max connected peers",
			mutate:  func(c *Config) { c.MaxConnectedPeers = 0 },
			wantErr: true,
		},
		{
			name:    "negative max connected peers",
			mutate:  func(c *Config) { c.MaxConnectedPeers = -5 },
			wantErr: true,
		},
		{
			name: "valid reachability public and relay peers",
			mutate: func(c *Config) {
				c.Reachability = "public"
				c.EnableRelayService = true
				c.RelayPeers = []string{validTestBootstrapPeer}
			},
			wantErr: false,
		},
		{
			name:    "valid reachability private",
			mutate:  func(c *Config) { c.Reachability = "private"; c.EnableAutoRelay = true; c.EnableHolePunching = true },
			wantErr: false,
		},
		{
			name:    "invalid reachability",
			mutate:  func(c *Config) { c.Reachability = "symmetric" },
			wantErr: true,
		},
		{
			name:    "invalid relay peer without p2p",
			mutate:  func(c *Config) { c.RelayPeers = []string{"/ip4/127.0.0.1/tcp/4001"} },
			wantErr: true,
		},
		{
			name:    "empty string in relay peers",
			mutate:  func(c *Config) { c.RelayPeers = []string{"  "} },
			wantErr: true,
		},
		{
			name:    "empty rendezvous namespace",
			mutate:  func(c *Config) { c.RendezvousNamespace = " " },
			wantErr: true,
		},
		{
			name:    "non-positive discovery interval",
			mutate:  func(c *Config) { c.DiscoveryInterval = 0 },
			wantErr: true,
		},
		{
			name:    "non-positive discovery timeout",
			mutate:  func(c *Config) { c.DiscoveryTimeout = 0 },
			wantErr: true,
		},
		{
			name:    "non-positive announcement interval",
			mutate:  func(c *Config) { c.AnnouncementInterval = 0 },
			wantErr: true,
		},
		{
			name:    "non-positive shutdown timeout",
			mutate:  func(c *Config) { c.ShutdownTimeout = 0 },
			wantErr: true,
		},
		{
			name:    "empty node announcement topic",
			mutate:  func(c *Config) { c.NodeAnnouncementTopic = "" },
			wantErr: true,
		},
	}

	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			cfg := Default()
			tc.mutate(&cfg)
			err := cfg.Validate()
			if tc.wantErr && !errors.Is(err, ErrInvalidConfig) {
				t.Fatalf("Validate() error = %v, want ErrInvalidConfig", err)
			}
			if !tc.wantErr && err != nil {
				t.Fatalf("Validate() unexpected error = %v", err)
			}
		})
	}
}

func TestParseListenAddrs(t *testing.T) {
	got := ParseListenAddrs(" /ip4/127.0.0.1/tcp/4001 , /ip4/0.0.0.0/tcp/4002 , ")
	if len(got) != 2 || got[0] != "/ip4/127.0.0.1/tcp/4001" || got[1] != "/ip4/0.0.0.0/tcp/4002" {
		t.Fatalf("ParseListenAddrs() = %v", got)
	}
	if empty := ParseListenAddrs("   "); len(empty) != 0 {
		t.Fatalf("ParseListenAddrs(blank) = %v, want empty", empty)
	}
}

func TestParseBootstrapPeers(t *testing.T) {
	got := ParseBootstrapPeers(" " + validTestBootstrapPeer + " , ")
	if len(got) != 1 || got[0] != validTestBootstrapPeer {
		t.Fatalf("ParseBootstrapPeers() = %v", got)
	}
}
