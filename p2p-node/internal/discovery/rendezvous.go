package discovery

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"

	dht "github.com/libp2p/go-libp2p-kad-dht"
	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/p2p/discovery/routing"
	ma "github.com/multiformats/go-multiaddr"
)

// RendezvousService advertises this node and discovers peers under a versioned namespace
// using libp2p RoutingDiscovery over the Kademlia DHT.
//
// In libp2p RoutingDiscovery, the namespace string (e.g. "/peerforge/v1/peers") is hashed
// with SHA-256 into a CID; peers publish provider records for that CID and query providers
// to locate other participating peers. Provider records expire according to DHT TTL rules
// and must be refreshed periodically.
type RendezvousService struct {
	rd        *routing.RoutingDiscovery
	host      host.Host
	namespace string
	interval  time.Duration
	timeout   time.Duration

	mu               sync.Mutex
	started          bool
	discoveryStarted bool
	cancels          []context.CancelFunc
	wg               sync.WaitGroup
	closeOnce        sync.Once

	inFlightMu        sync.Mutex
	inFlight          map[peer.ID]struct{}
	maxConnectedPeers int
}

// NewRendezvousService constructs a RoutingDiscovery-backed rendezvous service.
func NewRendezvousService(d *dht.IpfsDHT, h host.Host, namespace string, interval, timeout time.Duration) (*RendezvousService, error) {
	if d == nil {
		return nil, errors.New("DHT instance is nil")
	}
	if h == nil {
		return nil, errors.New("host is nil")
	}
	if namespace == "" {
		return nil, errors.New("rendezvous namespace is empty")
	}
	if interval <= 0 {
		return nil, errors.New("discovery interval must be positive")
	}
	if timeout <= 0 {
		return nil, errors.New("discovery timeout must be positive")
	}

	return &RendezvousService{
		rd:                routing.NewRoutingDiscovery(d),
		host:              h,
		namespace:         namespace,
		interval:          interval,
		timeout:           timeout,
		inFlight:          make(map[peer.ID]struct{}),
		maxConnectedPeers: 50,
	}, nil
}

// SetMaxConnectedPeers configures the maximum number of connected peers allowed before discovery stops dialing.
func (r *RendezvousService) SetMaxConnectedPeers(maxPeers int) {
	r.inFlightMu.Lock()
	r.maxConnectedPeers = maxPeers
	r.inFlightMu.Unlock()
}

// AdvertiseOnce publishes a single provider advertisement in the rendezvous namespace.
func (r *RendezvousService) AdvertiseOnce(ctx context.Context) (time.Duration, error) {
	advCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline {
		advCtx, cancel = context.WithTimeout(ctx, r.timeout)
		defer cancel()
	}

	ttl, err := r.rd.Advertise(advCtx, r.namespace)
	if err != nil {
		return 0, fmt.Errorf("advertise in namespace %q: %w", r.namespace, err)
	}
	return ttl, nil
}

// Start begins periodic rendezvous advertisement in the background until ctx is canceled or Close is called.
func (r *RendezvousService) Start(ctx context.Context) {
	r.mu.Lock()
	if r.started {
		r.mu.Unlock()
		return
	}
	r.started = true
	loopCtx, cancel := context.WithCancel(ctx)
	r.cancels = append(r.cancels, cancel)
	r.wg.Add(1)
	r.mu.Unlock()

	go func() {
		defer r.wg.Done()

		// Initial best-effort advertisement; failures are non-fatal when routing table is still warming up.
		_, _ = r.AdvertiseOnce(loopCtx)

		ticker := time.NewTicker(r.interval)
		defer ticker.Stop()

		for {
			select {
			case <-loopCtx.Done():
				return
			case <-ticker.C:
				_, _ = r.AdvertiseOnce(loopCtx)
			}
		}
	}()
}

// DiscoverPeers queries the rendezvous namespace for participating peers.
// It deduplicates results, excludes this node, and returns AddrInfo records without dialing.
func (r *RendezvousService) DiscoverPeers(ctx context.Context) ([]peer.AddrInfo, error) {
	findCtx := ctx
	var cancel context.CancelFunc
	if _, hasDeadline := ctx.Deadline(); !hasDeadline {
		findCtx, cancel = context.WithTimeout(ctx, r.timeout)
		defer cancel()
	}

	peerCh, err := r.rd.FindPeers(findCtx, r.namespace)
	if err != nil {
		return nil, fmt.Errorf("find peers in namespace %q: %w", r.namespace, err)
	}

	seen := make(map[peer.ID]peer.AddrInfo)
	order := make([]peer.ID, 0)

	for {
		select {
		case <-findCtx.Done():
			return collectPeers(seen, order), findCtx.Err()
		case info, ok := <-peerCh:
			if !ok {
				return collectPeers(seen, order), nil
			}
			if info.ID == "" || info.ID == r.host.ID() || len(info.Addrs) == 0 {
				continue
			}
			if existing, exists := seen[info.ID]; exists {
				existing.Addrs = mergeUniqueAddrs(existing.Addrs, info.Addrs)
				seen[info.ID] = existing
				continue
			}
			seen[info.ID] = info
			order = append(order, info.ID)
		}
	}
}

// StartDiscovery begins periodic rendezvous peer discovery and connects to newly discovered peers
// until ctx is canceled or Close is called. Temporary dial failures do not terminate the loop.
func (r *RendezvousService) StartDiscovery(ctx context.Context, dialTimeout time.Duration) {
	r.mu.Lock()
	if r.discoveryStarted {
		r.mu.Unlock()
		return
	}
	r.discoveryStarted = true
	loopCtx, cancel := context.WithCancel(ctx)
	r.cancels = append(r.cancels, cancel)
	r.wg.Add(1)
	r.mu.Unlock()

	go func() {
		defer r.wg.Done()

		_, _ = r.DiscoverAndConnectOnce(loopCtx, dialTimeout)

		ticker := time.NewTicker(r.interval)
		defer ticker.Stop()

		for {
			select {
			case <-loopCtx.Done():
				return
			case <-ticker.C:
				_, _ = r.DiscoverAndConnectOnce(loopCtx, dialTimeout)
			}
		}
	}()
}

// DiscoverAndConnectOnce queries the rendezvous namespace, skips self and already-connected peers,
// prevents duplicate concurrent dials, and connects to newly discovered peers with dialTimeout.
func (r *RendezvousService) DiscoverAndConnectOnce(ctx context.Context, dialTimeout time.Duration) ([]peer.ID, error) {
	peers, err := r.DiscoverPeers(ctx)
	if len(peers) == 0 {
		return nil, err
	}

	var (
		wg        sync.WaitGroup
		mu        sync.Mutex
		connected []peer.ID
	)

	for _, info := range peers {
		if info.ID == r.host.ID() || len(info.Addrs) == 0 {
			continue
		}
		if r.host.Network().Connectedness(info.ID) == network.Connected {
			continue
		}
		acquired, capReached := r.tryAcquireDialSlot(info.ID)
		if capReached {
			break
		}
		if !acquired {
			continue
		}

		wg.Add(1)
		go func(target peer.AddrInfo) {
			defer wg.Done()
			defer r.releaseDial(target.ID)

			if r.host.Network().Connectedness(target.ID) == network.Connected {
				return
			}

			dialCtx := ctx
			var cancel context.CancelFunc
			if dialTimeout > 0 {
				dialCtx, cancel = context.WithTimeout(ctx, dialTimeout)
				defer cancel()
			}

			if dialErr := r.host.Connect(dialCtx, target); dialErr != nil {
				return
			}
			mu.Lock()
			connected = append(connected, target.ID)
			mu.Unlock()
		}(info)
	}

	wg.Wait()
	return connected, err
}

func (r *RendezvousService) acquireDial(id peer.ID) bool {
	acquired, _ := r.tryAcquireDialSlot(id)
	return acquired
}

func (r *RendezvousService) tryAcquireDialSlot(id peer.ID) (acquired bool, capReached bool) {
	r.inFlightMu.Lock()
	defer r.inFlightMu.Unlock()
	if _, busy := r.inFlight[id]; busy {
		return false, false
	}
	if r.maxConnectedPeers > 0 && len(r.host.Network().Peers())+len(r.inFlight) >= r.maxConnectedPeers {
		return false, true
	}
	r.inFlight[id] = struct{}{}
	return true, false
}

func (r *RendezvousService) releaseDial(id peer.ID) {
	r.inFlightMu.Lock()
	delete(r.inFlight, id)
	r.inFlightMu.Unlock()
}

// Close stops background advertisement and discovery loops and waits for all goroutines to exit.
func (r *RendezvousService) Close() error {
	r.closeOnce.Do(func() {
		r.mu.Lock()
		cancels := append([]context.CancelFunc(nil), r.cancels...)
		r.mu.Unlock()
		for _, cancel := range cancels {
			if cancel != nil {
				cancel()
			}
		}
		r.wg.Wait()
	})
	return nil
}

func collectPeers(seen map[peer.ID]peer.AddrInfo, order []peer.ID) []peer.AddrInfo {
	out := make([]peer.AddrInfo, 0, len(order))
	for _, id := range order {
		out = append(out, seen[id])
	}
	return out
}

func mergeUniqueAddrs(a, b []ma.Multiaddr) []ma.Multiaddr {
	seen := make(map[string]struct{}, len(a)+len(b))
	merged := make([]ma.Multiaddr, 0, len(a)+len(b))
	for _, addr := range a {
		key := string(addr.Bytes())
		if _, ok := seen[key]; !ok {
			seen[key] = struct{}{}
			merged = append(merged, addr)
		}
	}
	for _, addr := range b {
		key := string(addr.Bytes())
		if _, ok := seen[key]; !ok {
			seen[key] = struct{}{}
			merged = append(merged, addr)
		}
	}
	return merged
}
