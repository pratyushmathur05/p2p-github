package discovery

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"

	dht "github.com/libp2p/go-libp2p-kad-dht"
	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/core/protocol"

	"github.com/peerforge/p2p-node/internal/config"
)

// DHTProtocolPrefix isolates PeerForge's Kademlia DHT (/peerforge/kad/1.0.0) from the public IPFS DHT.
const DHTProtocolPrefix protocol.ID = "/peerforge"

var (
	// ErrDHTClosed indicates an operation was attempted after the DHT was closed.
	ErrDHTClosed = errors.New("DHT service is closed")
)

// ParseDHTMode maps a configuration mode string to a libp2p Kademlia DHT ModeOpt.
func ParseDHTMode(mode string) (dht.ModeOpt, error) {
	switch mode {
	case "", "auto":
		return dht.ModeAuto, nil
	case "client":
		return dht.ModeClient, nil
	case "server":
		return dht.ModeServer, nil
	case "auto-server":
		return dht.ModeAutoServer, nil
	default:
		return 0, fmt.Errorf("%w: unsupported DHT mode %q", config.ErrInvalidConfig, mode)
	}
}

// DHTService manages the node's Kademlia DHT lifecycle.
type DHTService struct {
	dht     *dht.IpfsDHT
	timeout time.Duration

	closeOnce sync.Once
	mu        sync.RWMutex
	closed    bool
}

// NewDHT initializes a Kademlia DHT instance on h using cfg and optional bootstrap peers.
func NewDHT(h host.Host, cfg config.Config, bootstrapPeers []peer.AddrInfo) (*DHTService, error) {
	if h == nil {
		return nil, errors.New("libp2p host is nil")
	}
	if err := cfg.Validate(); err != nil {
		return nil, err
	}

	mode, err := ParseDHTMode(cfg.DHTMode)
	if err != nil {
		return nil, err
	}

	opts := []dht.Option{
		dht.Mode(mode),
		dht.ProtocolPrefix(DHTProtocolPrefix),
	}
	if len(bootstrapPeers) > 0 {
		opts = append(opts, dht.BootstrapPeers(bootstrapPeers...))
	}

	d, err := dht.New(h, opts...)
	if err != nil {
		return nil, fmt.Errorf("create Kademlia DHT: %w", err)
	}

	return &DHTService{
		dht:     d,
		timeout: cfg.DiscoveryTimeout,
	}, nil
}

// Bootstrap triggers a DHT routing-table refresh with a bounded timeout.
func (s *DHTService) Bootstrap(ctx context.Context) error {
	s.mu.RLock()
	isClosed := s.closed
	s.mu.RUnlock()
	if isClosed {
		return ErrDHTClosed
	}

	bootCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline && s.timeout > 0 {
		bootCtx, cancel = context.WithTimeout(ctx, s.timeout)
		defer cancel()
	}

	if err := s.dht.Bootstrap(bootCtx); err != nil {
		return fmt.Errorf("bootstrap DHT: %w", err)
	}
	return nil
}

// DHT returns the underlying IpfsDHT instance.
func (s *DHTService) DHT() *dht.IpfsDHT {
	return s.dht
}

// Close shuts down the DHT and releases its resources.
func (s *DHTService) Close() error {
	var closeErr error
	s.closeOnce.Do(func() {
		s.mu.Lock()
		s.closed = true
		s.mu.Unlock()
		closeErr = s.dht.Close()
	})
	return closeErr
}
