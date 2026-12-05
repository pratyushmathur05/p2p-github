package identity

import (
	"errors"
	"fmt"

	"github.com/libp2p/go-libp2p/core/crypto"
	pb "github.com/libp2p/go-libp2p/core/crypto/pb"
	"github.com/libp2p/go-libp2p/core/peer"
)

var (
	// ErrInvalidSignature indicates that signature verification failed or inputs were invalid.
	ErrInvalidSignature = errors.New("invalid signature")
	// ErrPeerIDMismatch indicates that a public key does not correspond to the expected Peer ID.
	ErrPeerIDMismatch = errors.New("public key does not match peer ID")
)

// Sign signs message using the identity's Ed25519 private key.
func (id *Identity) Sign(message []byte) ([]byte, error) {
	return Sign(id, message)
}

// Verify checks signature against message using the identity's Ed25519 public key.
func (id *Identity) Verify(message, signature []byte) error {
	if id == nil {
		return fmt.Errorf("%w: identity is nil", ErrInvalidIdentity)
	}
	return Verify(id.pubKey, message, signature)
}

// Sign signs message with the given Identity's private key.
func Sign(id *Identity, message []byte) ([]byte, error) {
	if id == nil || id.privKey == nil {
		return nil, fmt.Errorf("%w: private key is nil", ErrInvalidIdentity)
	}
	sig, err := id.privKey.Sign(message)
	if err != nil {
		return nil, fmt.Errorf("sign message: %w", err)
	}
	return sig, nil
}

// Verify verifies an Ed25519 signature for message using pubKey.
func Verify(pubKey crypto.PubKey, message, signature []byte) error {
	if pubKey == nil {
		return fmt.Errorf("%w: public key is nil", ErrInvalidSignature)
	}
	if pubKey.Type() != pb.KeyType_Ed25519 {
		return fmt.Errorf("%w: unsupported key type %v", ErrInvalidSignature, pubKey.Type())
	}
	if len(signature) == 0 {
		return fmt.Errorf("%w: empty signature", ErrInvalidSignature)
	}

	ok, err := pubKey.Verify(message, signature)
	if err != nil {
		return fmt.Errorf("%w: %v", ErrInvalidSignature, err)
	}
	if !ok {
		return ErrInvalidSignature
	}
	return nil
}

// VerifyWithPeerID verifies that pubKey derives expectedPeerID and that signature is valid for message.
func VerifyWithPeerID(expectedPeerID peer.ID, pubKey crypto.PubKey, message, signature []byte) error {
	if expectedPeerID == "" {
		return fmt.Errorf("%w: expected peer ID is empty", ErrPeerIDMismatch)
	}
	if pubKey == nil {
		return fmt.Errorf("%w: public key is nil", ErrInvalidSignature)
	}

	derived, err := peer.IDFromPublicKey(pubKey)
	if err != nil {
		return fmt.Errorf("%w: derive peer ID: %v", ErrInvalidIdentity, err)
	}
	if derived != expectedPeerID {
		return fmt.Errorf("%w: expected %s, got %s", ErrPeerIDMismatch, expectedPeerID, derived)
	}

	return Verify(pubKey, message, signature)
}
