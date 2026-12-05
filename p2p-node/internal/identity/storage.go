package identity

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"

	"github.com/libp2p/go-libp2p/core/crypto"
)

const (
	defaultDirName  = ".peerforge"
	identitySubdir  = "identity"
	defaultKeyFile  = "node.key"
	dirPermissions  = 0o700
	filePermissions = 0o600
)

var (
	// ErrInsecurePermissions indicates that an identity key file has overly permissive access rights.
	ErrInsecurePermissions = errors.New("identity file permissions are too permissive")
)

// DefaultKeyPath returns the default local path for the node's private key (~/.peerforge/identity/node.key).
func DefaultKeyPath() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", fmt.Errorf("determine user home directory: %w", err)
	}
	return filepath.Join(home, defaultDirName, identitySubdir, defaultKeyFile), nil
}

// Load reads and validates an existing node identity from path.
func Load(path string) (*Identity, error) {
	if path == "" {
		return nil, fmt.Errorf("%w: identity path is empty", ErrInvalidIdentity)
	}

	info, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	if info.IsDir() {
		return nil, fmt.Errorf("%w: identity path %q is a directory", ErrInvalidIdentity, path)
	}

	if err := checkFilePermissions(info, path); err != nil {
		return nil, err
	}

	data, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read identity file: %w", err)
	}
	if len(data) == 0 {
		return nil, fmt.Errorf("%w: identity file is empty", ErrInvalidIdentity)
	}

	priv, err := crypto.UnmarshalPrivateKey(data)
	if err != nil {
		return nil, fmt.Errorf("%w: unmarshal private key: %v", ErrInvalidIdentity, err)
	}

	return FromPrivateKey(priv)
}

// Save persists an Identity's private key to path with restrictive permissions (0600).
// It refuses to overwrite an existing file at path.
func Save(path string, id *Identity) error {
	if path == "" {
		return fmt.Errorf("%w: identity path is empty", ErrInvalidIdentity)
	}
	if id == nil {
		return fmt.Errorf("%w: identity is nil", ErrInvalidIdentity)
	}

	data, err := id.marshalPrivateKey()
	if err != nil {
		return err
	}

	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, dirPermissions); err != nil {
		return fmt.Errorf("create identity directory: %w", err)
	}

	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, filePermissions)
	if err != nil {
		return err
	}

	writeErr := writeAllAndSync(f, data)
	closeErr := f.Close()
	if writeErr != nil || closeErr != nil {
		_ = os.Remove(path)
		if writeErr != nil {
			return fmt.Errorf("write identity file: %w", writeErr)
		}
		return fmt.Errorf("close identity file: %w", closeErr)
	}

	if err := applyFilePermissions(path); err != nil {
		_ = os.Remove(path)
		return err
	}

	return nil
}

// LoadOrCreate loads an existing identity from path if present, or generates and saves a new one.
// The returned boolean is true when a new identity was created and false when an existing one was loaded.
// Malformed, corrupted, or insecurely permissioned existing files are never overwritten.
func LoadOrCreate(path string) (*Identity, bool, error) {
	id, err := Load(path)
	if err == nil {
		return id, false, nil
	}
	if !errors.Is(err, os.ErrNotExist) {
		return nil, false, err
	}

	id, err = Generate()
	if err != nil {
		return nil, false, err
	}

	if err := Save(path, id); err != nil {
		if errors.Is(err, os.ErrExist) {
			loaded, loadErr := Load(path)
			if loadErr != nil {
				return nil, false, loadErr
			}
			return loaded, false, nil
		}
		return nil, false, err
	}

	return id, true, nil
}

func writeAllAndSync(f *os.File, data []byte) error {
	for len(data) > 0 {
		n, err := f.Write(data)
		if err != nil {
			return err
		}
		data = data[n:]
	}
	return f.Sync()
}
