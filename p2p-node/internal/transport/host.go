package transport

import (
	"context"
	"errors"
	"fmt"
	"sync"

	"github.com/libp2p/go-libp2p"
	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/peer"
	ma "github.com/multiformats/go-multiaddr"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
)

var (
	// ErrHostClosed indicates an operation was attempted on a closed host.
	ErrHostClosed = errors.New("libp2p host is closed")
)

// Host wraps a libp2p host configured with a PeerForge Ed25519 identity and signed ping service.
type Host struct {
	h    host.Host
	id   *identity.Identity
	cfg  config.Config
	ping *PingService

	closeOnce sync.Once
	closed    bool
	mu        sync.RWMutex
}

// NewHost initializes and starts a libp2p host using the provided identity and configuration.
func NewHost(_ context.Context, id *identity.Identity, cfg config.Config) (*Host, error) {
	opts, err := buildHostOptions(id, cfg)
	if err != nil {
		return nil, err
	}

	h, err := libp2p.New(opts...)
	if err != nil {
		return nil, fmt.Errorf("create libp2p host: %w", err)
	}

	if h.ID() != id.PeerID() {
		_ = h.Close()
		return nil, fmt.Errorf("host peer ID %s does not match identity peer ID %s", h.ID(), id.PeerID())
	}
	if len(h.Addrs()) == 0 {
		_ = h.Close()
		return nil, errors.New("libp2p host started with no listening addresses")
	}

	wrapped := &Host{
		h:   h,
		id:  id,
		cfg: cfg,
	}
	wrapped.ping = NewPingService(h, id, cfg.StreamTimeout, cfg.MaxMessageSize)
	wrapped.ping.Register()

	return wrapped, nil
}

// PeerID returns the host's authenticated libp2p Peer ID.
func (h *Host) PeerID() peer.ID {
	return h.h.ID()
}

// Addrs returns the host's current listening multiaddresses.
func (h *Host) Addrs() []ma.Multiaddr {
	return h.h.Addrs()
}

// FullAddrs returns the host's listening multiaddresses with the /p2p/<peerID> component encapsulated.
func (h *Host) FullAddrs() []string {
	addrs := h.h.Addrs()
	p2pSuffix, err := ma.NewMultiaddr("/p2p/" + h.h.ID().String())
	if err != nil {
		return nil
	}
	out := make([]string, 0, len(addrs))
	for _, a := range addrs {
		out = append(out, a.Encapsulate(p2pSuffix).String())
	}
	return out
}

// Libp2pHost returns the underlying libp2p host interface.
func (h *Host) Libp2pHost() host.Host {
	return h.h
}

// Connect dials a remote peer identified by a full multiaddress (including /p2p/<peerID>).
func (h *Host) Connect(ctx context.Context, targetAddr string) (peer.ID, error) {
	h.mu.RLock()
	isClosed := h.closed
	h.mu.RUnlock()
	if isClosed {
		return "", ErrHostClosed
	}

	info, err := peer.AddrInfoFromString(targetAddr)
	if err != nil {
		return "", fmt.Errorf("parse target multiaddr %q: %w", targetAddr, err)
	}
	if info.ID == "" {
		return "", fmt.Errorf("target multiaddr %q does not include a /p2p peer ID", targetAddr)
	}
	if info.ID == h.h.ID() {
		return "", errors.New("cannot connect host to itself")
	}

	dialCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline {
		dialCtx, cancel = context.WithTimeout(ctx, h.cfg.DialTimeout)
		defer cancel()
	}

	if err := h.h.Connect(dialCtx, *info); err != nil {
		return "", fmt.Errorf("connect to peer %s: %w", info.ID, err)
	}
	return info.ID, nil
}

// Ping sends a signed ping message to target and verifies the signed pong response.
func (h *Host) Ping(ctx context.Context, target peer.ID) (*PingResult, error) {
	h.mu.RLock()
	isClosed := h.closed
	h.mu.RUnlock()
	if isClosed {
		return nil, ErrHostClosed
	}
	return h.ping.Ping(ctx, target)
}

// Close gracefully shuts down the libp2p host and releases network resources.
func (h *Host) Close() error {
	var closeErr error
	h.closeOnce.Do(func() {
		h.mu.Lock()
		h.closed = true
		h.mu.Unlock()
		closeErr = h.h.Close()
	})
	return closeErr
}
