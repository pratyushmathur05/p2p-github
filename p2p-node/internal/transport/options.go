package transport

import (
	"fmt"
	"time"

	"github.com/libp2p/go-libp2p"
	"github.com/libp2p/go-libp2p/core/peer"
	"github.com/libp2p/go-libp2p/p2p/host/autorelay"
	"github.com/libp2p/go-libp2p/p2p/protocol/circuitv2/relay"
	"github.com/libp2p/go-libp2p/p2p/security/noise"
	libp2ptls "github.com/libp2p/go-libp2p/p2p/security/tls"

	"github.com/peerforge/p2p-node/internal/config"
	"github.com/peerforge/p2p-node/internal/identity"
)

func buildHostOptions(id *identity.Identity, cfg config.Config) ([]libp2p.Option, error) {
	if id == nil {
		return nil, fmt.Errorf("%w: identity is nil", identity.ErrInvalidIdentity)
	}
	if err := cfg.Validate(); err != nil {
		return nil, err
	}

	idOpt, err := id.Libp2pIdentityOption()
	if err != nil {
		return nil, err
	}

	// Explicitly configure authenticated and encrypted security transports (TLS 1.3 and Noise).
	// Insecure/plaintext transport is never enabled.
	opts := []libp2p.Option{
		idOpt,
		libp2p.ListenAddrStrings(cfg.ListenAddrs...),
		libp2p.Security(libp2ptls.ID, libp2ptls.New),
		libp2p.Security(noise.ID, noise.New),
		libp2p.DefaultTransports,
		libp2p.DefaultMuxers,
	}

	switch cfg.Reachability {
	case "public":
		opts = append(opts, libp2p.ForceReachabilityPublic())
	case "private":
		opts = append(opts, libp2p.ForceReachabilityPrivate())
	}

	if cfg.EnableRelayService {
		res := relay.DefaultResources()
		res.MaxReservations = 128
		res.MaxCircuits = 16
		res.MaxReservationsPerIP = 8
		res.MaxReservationsPerASN = 32
		res.Limit = &relay.RelayLimit{
			Duration: 10 * time.Minute,
			Data:     512 * 1024 * 1024, // 512 MiB per relayed connection
		}
		opts = append(opts,
			libp2p.EnableRelayService(relay.WithResources(res)),
			libp2p.EnableNATService(),
		)
	}

	if cfg.EnableHolePunching {
		opts = append(opts, libp2p.EnableHolePunching())
	}

	if cfg.EnableAutoRelay {
		rawRelays := cfg.RelayPeers
		if len(rawRelays) == 0 {
			rawRelays = cfg.BootstrapPeers
		}
		if len(rawRelays) > 0 {
			relays, err := parsePeerAddrInfos(rawRelays)
			if err != nil {
				return nil, fmt.Errorf("parse static relay peers: %w", err)
			}
			if len(relays) > 0 {
				opts = append(opts, libp2p.EnableAutoRelayWithStaticRelays(
					relays,
					autorelay.WithMinCandidates(1),
					autorelay.WithBootDelay(0),
				))
			}
		}
	}

	return opts, nil
}

func parsePeerAddrInfos(addrs []string) ([]peer.AddrInfo, error) {
	seen := make(map[peer.ID]struct{}, len(addrs))
	out := make([]peer.AddrInfo, 0, len(addrs))
	for _, raw := range addrs {
		info, err := peer.AddrInfoFromString(raw)
		if err != nil {
			return nil, err
		}
		if info.ID == "" {
			continue
		}
		if _, dup := seen[info.ID]; dup {
			continue
		}
		seen[info.ID] = struct{}{}
		out = append(out, *info)
	}
	return out, nil
}
