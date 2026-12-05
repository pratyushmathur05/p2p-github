package identity

import (
	"crypto/rand"
	"encoding/base64"
	"errors"
	"fmt"

	"github.com/libp2p/go-libp2p"
	"github.com/libp2p/go-libp2p/core/crypto"
	pb "github.com/libp2p/go-libp2p/core/crypto/pb"
	"github.com/libp2p/go-libp2p/core/peer"
)

var (
	// ErrInvalidIdentity indicates that identity data is nil, malformed, or uses an unsupported key type.
	ErrInvalidIdentity = errors.New("invalid peer identity")
)

// Identity holds a node's Ed25519 cryptographic identity and derived libp2p Peer ID.
// The private key is kept unexported to prevent accidental exposure or serialization.
type Identity struct {
	privKey crypto.PrivKey
	pubKey  crypto.PubKey
	peerID  peer.ID
}

// Generate creates a new Ed25519 key pair and derives its libp2p Peer ID.
func Generate() (*Identity, error) {
	priv, _, err := crypto.GenerateEd25519Key(rand.Reader)
	if err != nil {
		return nil, fmt.Errorf("generate ed25519 key: %w", err)
	}
	return FromPrivateKey(priv)
}

// FromPrivateKey constructs and validates an Identity from an existing libp2p private key.
// Only Ed25519 keys are accepted.
func FromPrivateKey(priv crypto.PrivKey) (*Identity, error) {
	if priv == nil {
		return nil, fmt.Errorf("%w: private key is nil", ErrInvalidIdentity)
	}
	if priv.Type() != pb.KeyType_Ed25519 {
		return nil, fmt.Errorf("%w: unsupported key type %v (expected Ed25519)", ErrInvalidIdentity, priv.Type())
	}

	pub := priv.GetPublic()
	if pub == nil {
		return nil, fmt.Errorf("%w: derived public key is nil", ErrInvalidIdentity)
	}

	pid, err := peer.IDFromPublicKey(pub)
	if err != nil {
		return nil, fmt.Errorf("%w: derive peer ID: %v", ErrInvalidIdentity, err)
	}
	if err := pid.Validate(); err != nil {
		return nil, fmt.Errorf("%w: invalid derived peer ID: %v", ErrInvalidIdentity, err)
	}

	return &Identity{
		privKey: priv,
		pubKey:  pub,
		peerID:  pid,
	}, nil
}

// PeerID returns the libp2p Peer ID derived from the node's public key.
func (id *Identity) PeerID() peer.ID {
	if id == nil {
		return ""
	}
	return id.peerID
}

// PublicKey returns the node's Ed25519 public key.
func (id *Identity) PublicKey() crypto.PubKey {
	if id == nil {
		return nil
	}
	return id.pubKey
}

// PublicKeyString returns the base64-encoded raw Ed25519 public key bytes.
func (id *Identity) PublicKeyString() (string, error) {
	if id == nil || id.pubKey == nil {
		return "", fmt.Errorf("%w: public key is nil", ErrInvalidIdentity)
	}
	raw, err := id.pubKey.Raw()
	if err != nil {
		return "", fmt.Errorf("extract raw public key: %w", err)
	}
	return base64.StdEncoding.EncodeToString(raw), nil
}

// String implements fmt.Stringer without ever exposing private key material.
func (id *Identity) String() string {
	if id == nil {
		return "Identity<nil>"
	}
	return fmt.Sprintf("Identity{PeerID: %s}", id.peerID.String())
}

// GoString implements fmt.GoStringer without ever exposing private key material.
func (id *Identity) GoString() string {
	return id.String()
}

func (id *Identity) marshalPrivateKey() ([]byte, error) {
	if id == nil || id.privKey == nil {
		return nil, fmt.Errorf("%w: private key is nil", ErrInvalidIdentity)
	}
	data, err := crypto.MarshalPrivateKey(id.privKey)
	if err != nil {
		return nil, fmt.Errorf("marshal private key: %w", err)
	}
	return data, nil
}

// Libp2pIdentityOption returns a libp2p host option configured with this identity's key pair
// without exposing the underlying private key to callers.
func (id *Identity) Libp2pIdentityOption() (libp2p.Option, error) {
	if id == nil || id.privKey == nil {
		return nil, fmt.Errorf("%w: private key is nil", ErrInvalidIdentity)
	}
	return libp2p.Identity(id.privKey), nil
}
