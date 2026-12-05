//go:build !windows

package identity

import (
	"fmt"
	"os"
)

func applyFilePermissions(_ string) error {
	// File is already created atomically with 0600 permissions via os.OpenFile.
	return nil
}

func checkFilePermissions(info os.FileInfo, path string) error {
	if perm := info.Mode().Perm(); perm&0o077 != 0 {
		return fmt.Errorf("%w: %q has mode %04o (expected 0600)", ErrInsecurePermissions, path, perm)
	}
	return nil
}
