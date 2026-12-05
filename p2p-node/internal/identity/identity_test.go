package identity

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/libp2p/go-libp2p/core/crypto"
)

func TestGenerateIdentity(t *testing.T) {
	id, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}
	if id == nil {
		t.Fatal("Generate() returned nil identity")
	}
	if err := id.PeerID().Validate(); err != nil {
		t.Fatalf("generated PeerID invalid: %v", err)
	}
	pubStr, err := id.PublicKeyString()
	if err != nil {
		t.Fatalf("PublicKeyString() error = %v", err)
	}
	if pubStr == "" {
		t.Fatal("PublicKeyString() returned empty string")
	}
}

func TestSaveAndLoadConsistency(t *testing.T) {
	dir := t.TempDir()
	keyPath := filepath.Join(dir, "identity", "node.key")

	id1, created, err := LoadOrCreate(keyPath)
	if err != nil {
		t.Fatalf("first LoadOrCreate() error = %v", err)
	}
	if !created {
		t.Fatal("first LoadOrCreate() created = false, want true")
	}

	for i := 0; i < 3; i++ {
		id2, created2, err := LoadOrCreate(keyPath)
		if err != nil {
			t.Fatalf("reload %d LoadOrCreate() error = %v", i, err)
		}
		if created2 {
			t.Fatalf("reload %d LoadOrCreate() created = true, want false", i)
		}
		if id2.PeerID() != id1.PeerID() {
			t.Fatalf("reload %d PeerID mismatch: got %s, want %s", i, id2.PeerID(), id1.PeerID())
		}
		if !id2.PublicKey().Equals(id1.PublicKey()) {
			t.Fatalf("reload %d PublicKey mismatch", i)
		}
	}
}

func TestSaveRefusesOverwrite(t *testing.T) {
	dir := t.TempDir()
	keyPath := filepath.Join(dir, "node.key")

	id1, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}
	if err := Save(keyPath, id1); err != nil {
		t.Fatalf("Save() error = %v", err)
	}

	id2, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}
	if err := Save(keyPath, id2); !errors.Is(err, os.ErrExist) {
		t.Fatalf("second Save() error = %v, want os.ErrExist", err)
	}

	loaded, err := Load(keyPath)
	if err != nil {
		t.Fatalf("Load() error = %v", err)
	}
	if loaded.PeerID() != id1.PeerID() {
		t.Fatalf("original identity was overwritten: got %s, want %s", loaded.PeerID(), id1.PeerID())
	}
}

func TestSignAndVerify(t *testing.T) {
	id, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}
	other, err := Generate()
	if err != nil {
		t.Fatalf("Generate() other error = %v", err)
	}

	msg := []byte("peerforge signed announcement payload")
	sig, err := id.Sign(msg)
	if err != nil {
		t.Fatalf("Sign() error = %v", err)
	}
	if len(sig) == 0 {
		t.Fatal("Sign() returned empty signature")
	}

	if err := id.Verify(msg, sig); err != nil {
		t.Fatalf("Verify() valid signature failed: %v", err)
	}
	if err := VerifyWithPeerID(id.PeerID(), id.PublicKey(), msg, sig); err != nil {
		t.Fatalf("VerifyWithPeerID() valid signature failed: %v", err)
	}

	// Tampered message
	if err := id.Verify([]byte("tampered payload"), sig); !errors.Is(err, ErrInvalidSignature) {
		t.Fatalf("Verify(tampered msg) error = %v, want ErrInvalidSignature", err)
	}

	// Tampered signature
	badSig := append([]byte(nil), sig...)
	badSig[0] ^= 0xFF
	if err := id.Verify(msg, badSig); !errors.Is(err, ErrInvalidSignature) {
		t.Fatalf("Verify(tampered sig) error = %v, want ErrInvalidSignature", err)
	}

	// Wrong public key
	if err := Verify(other.PublicKey(), msg, sig); !errors.Is(err, ErrInvalidSignature) {
		t.Fatalf("Verify(wrong key) error = %v, want ErrInvalidSignature", err)
	}

	// PeerID mismatch
	if err := VerifyWithPeerID(other.PeerID(), id.PublicKey(), msg, sig); !errors.Is(err, ErrPeerIDMismatch) {
		t.Fatalf("VerifyWithPeerID(wrong peerID) error = %v, want ErrPeerIDMismatch", err)
	}

	// Empty signature & nil key
	if err := Verify(id.PublicKey(), msg, nil); !errors.Is(err, ErrInvalidSignature) {
		t.Fatalf("Verify(nil sig) error = %v, want ErrInvalidSignature", err)
	}
	if err := Verify(nil, msg, sig); !errors.Is(err, ErrInvalidSignature) {
		t.Fatalf("Verify(nil key) error = %v, want ErrInvalidSignature", err)
	}
}

func TestMissingAndCorruptedFiles(t *testing.T) {
	dir := t.TempDir()

	missingPath := filepath.Join(dir, "does-not-exist.key")
	if _, err := Load(missingPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("Load(missing) error = %v, want os.ErrNotExist", err)
	}

	// Corrupted bytes must be rejected and not overwritten by LoadOrCreate.
	corruptPath := filepath.Join(dir, "corrupt.key")
	corruptData := []byte("not-a-valid-libp2p-key")
	if err := os.WriteFile(corruptPath, corruptData, 0o600); err != nil {
		t.Fatalf("write corrupt file: %v", err)
	}

	if _, err := Load(corruptPath); !errors.Is(err, ErrInvalidIdentity) {
		t.Fatalf("Load(corrupt) error = %v, want ErrInvalidIdentity", err)
	}
	if _, _, err := LoadOrCreate(corruptPath); !errors.Is(err, ErrInvalidIdentity) {
		t.Fatalf("LoadOrCreate(corrupt) error = %v, want ErrInvalidIdentity", err)
	}
	after, err := os.ReadFile(corruptPath)
	if err != nil {
		t.Fatalf("read corrupt file after LoadOrCreate: %v", err)
	}
	if string(after) != string(corruptData) {
		t.Fatal("LoadOrCreate overwrote corrupted identity file")
	}

	// Empty file must be rejected.
	emptyPath := filepath.Join(dir, "empty.key")
	if err := os.WriteFile(emptyPath, nil, 0o600); err != nil {
		t.Fatalf("write empty file: %v", err)
	}
	if _, err := Load(emptyPath); !errors.Is(err, ErrInvalidIdentity) {
		t.Fatalf("Load(empty) error = %v, want ErrInvalidIdentity", err)
	}
}

func TestRejectMalformedAndNonEd25519Identities(t *testing.T) {
	if _, err := FromPrivateKey(nil); !errors.Is(err, ErrInvalidIdentity) {
		t.Fatalf("FromPrivateKey(nil) error = %v, want ErrInvalidIdentity", err)
	}

	// Generate an ECDSA key (non-Ed25519) and verify it is rejected both directly and on Load.
	ecdsaPriv, _, err := crypto.GenerateECDSAKeyPair(rand.Reader)
	if err != nil {
		t.Fatalf("GenerateECDSAKeyPair() error = %v", err)
	}
	if _, err := FromPrivateKey(ecdsaPriv); !errors.Is(err, ErrInvalidIdentity) {
		t.Fatalf("FromPrivateKey(ECDSA) error = %v, want ErrInvalidIdentity", err)
	}

	marshaled, err := crypto.MarshalPrivateKey(ecdsaPriv)
	if err != nil {
		t.Fatalf("MarshalPrivateKey(ECDSA) error = %v", err)
	}
	badTypePath := filepath.Join(t.TempDir(), "ecdsa.key")
	if err := os.WriteFile(badTypePath, marshaled, 0o600); err != nil {
		t.Fatalf("write ecdsa key: %v", err)
	}
	if _, err := Load(badTypePath); !errors.Is(err, ErrInvalidIdentity) {
		t.Fatalf("Load(ECDSA) error = %v, want ErrInvalidIdentity", err)
	}
}

func TestFilePermissions(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("POSIX permission bits (0600/0644) are not enforced on Windows")
	}

	dir := t.TempDir()
	keyPath := filepath.Join(dir, "identity", "node.key")

	id, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}
	if err := Save(keyPath, id); err != nil {
		t.Fatalf("Save() error = %v", err)
	}

	info, err := os.Stat(keyPath)
	if err != nil {
		t.Fatalf("Stat() error = %v", err)
	}
	if perm := info.Mode().Perm(); perm != 0o600 {
		t.Fatalf("saved key file permissions = %04o, want 0600", perm)
	}

	// Make file world-readable and ensure Load rejects it.
	if err := os.Chmod(keyPath, 0o644); err != nil {
		t.Fatalf("Chmod(0644) error = %v", err)
	}
	if _, err := Load(keyPath); !errors.Is(err, ErrInsecurePermissions) {
		t.Fatalf("Load(0644) error = %v, want ErrInsecurePermissions", err)
	}
}

func TestPrivateKeyNotExposedInFormatting(t *testing.T) {
	id, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}

	rawPriv, err := id.privKey.Raw()
	if err != nil {
		t.Fatalf("privKey.Raw() error = %v", err)
	}
	marshaledPriv, err := id.marshalPrivateKey()
	if err != nil {
		t.Fatalf("marshalPrivateKey() error = %v", err)
	}

	secrets := []string{
		string(rawPriv),
		base64.StdEncoding.EncodeToString(rawPriv),
		hex.EncodeToString(rawPriv),
		base64.StdEncoding.EncodeToString(marshaledPriv),
		hex.EncodeToString(marshaledPriv),
	}

	formatted := []string{
		id.String(),
		id.GoString(),
		fmt.Sprintf("%v", id),
		fmt.Sprintf("%+v", id),
		fmt.Sprintf("%#v", id),
	}

	for _, out := range formatted {
		for _, secret := range secrets {
			if secret != "" && strings.Contains(out, secret) {
				t.Fatalf("formatted identity output %q leaked private key material", out)
			}
		}
	}
}
