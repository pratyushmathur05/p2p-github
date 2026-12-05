package discovery

import (
	"context"
	"fmt"
	"sync"
	"time"

	"github.com/libp2p/go-libp2p/core/host"
	"github.com/libp2p/go-libp2p/core/network"
	"github.com/libp2p/go-libp2p/core/peer"
)

// ParseBootstrapPeers converts multiaddress strings (including /p2p/<peerID>) into peer.AddrInfo values.
func ParseBootstrapPeers(addrs []string) ([]peer.AddrInfo, error) {
	seen := make(map[peer.ID]struct{}, len(addrs))
	infos := make([]peer.AddrInfo, 0, len(addrs))
	for _, raw := range addrs {
		info, err := peer.AddrInfoFromString(raw)
		if err != nil {
			return nil, fmt.Errorf("parse bootstrap peer %q: %w", raw, err)
		}
		if info.ID == "" {
			return nil, fmt.Errorf("bootstrap peer %q is missing /p2p/<peerID>", raw)
		}
		if _, dup := seen[info.ID]; dup {
			continue
		}
		seen[info.ID] = struct{}{}
		infos = append(infos, *info)
	}
	return infos, nil
}

// ConnectBootstrapPeers connects h to the configured bootstrap peers concurrently with a bounded dial timeout.
// It skips self and already-connected peers, and returns the count of reachable bootstrap peers plus any per-peer errors.
func ConnectBootstrapPeers(ctx context.Context, h host.Host, peers []peer.AddrInfo, dialTimeout time.Duration) (int, []error) {
	if len(peers) == 0 {
		return 0, nil
	}

	var (
		wg        sync.WaitGroup
		mu        sync.Mutex
		connected int
		errs      []error
	)

	for _, info := range peers {
		if info.ID == h.ID() {
			continue
		}
		if h.Network().Connectedness(info.ID) == network.Connected {
			mu.Lock()
			connected++
			mu.Unlock()
			continue
		}

		wg.Add(1)
		go func(target peer.AddrInfo) {
			defer wg.Done()

			dialCtx := ctx
			var cancel context.CancelFunc
			if dialTimeout > 0 {
				dialCtx, cancel = context.WithTimeout(ctx, dialTimeout)
				defer cancel()
			}

			if err := h.Connect(dialCtx, target); err != nil {
				mu.Lock()
				errs = append(errs, fmt.Errorf("connect bootstrap peer %s: %w", target.ID, err))
				mu.Unlock()
				return
			}
			mu.Lock()
			connected++
			mu.Unlock()
		}(info)
	}

	wg.Wait()
	return connected, errs
}
