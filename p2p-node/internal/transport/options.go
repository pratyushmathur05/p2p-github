package transport

import (
	"fmt"

	"github.com/libp2p/go-libp2p"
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

	return opts, nil
}
