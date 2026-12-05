//go:build windows

package identity

import (
	"errors"
	"fmt"
	"path/filepath"
	"testing"

	"golang.org/x/sys/windows"
)

func TestWindowsACLProtection(t *testing.T) {
	dir := t.TempDir()
	keyPath := filepath.Join(dir, "identity", "node.key")

	id, err := Generate()
	if err != nil {
		t.Fatalf("Generate() error = %v", err)
	}
	if err := Save(keyPath, id); err != nil {
		t.Fatalf("Save() error = %v", err)
	}

	// Saved file must load cleanly with its restricted DACL.
	loaded, err := Load(keyPath)
	if err != nil {
		t.Fatalf("Load() with protected DACL error = %v", err)
	}
	if loaded.PeerID() != id.PeerID() {
		t.Fatalf("PeerID mismatch: got %s, want %s", loaded.PeerID(), id.PeerID())
	}

	// Grant BUILTIN\Users (S-1-5-32-545) read access and ensure Load rejects it.
	userSID, err := currentUserSID()
	if err != nil {
		t.Fatalf("currentUserSID() error = %v", err)
	}
	sddl := fmt.Sprintf("D:P(A;;FA;;;%s)(A;;FR;;;S-1-5-32-545)", userSID.String())
	sd, err := windows.SecurityDescriptorFromString(sddl)
	if err != nil {
		t.Fatalf("SecurityDescriptorFromString() error = %v", err)
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		t.Fatalf("sd.DACL() error = %v", err)
	}
	if err := windows.SetNamedSecurityInfo(
		keyPath,
		windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION,
		nil,
		nil,
		dacl,
		nil,
	); err != nil {
		t.Fatalf("SetNamedSecurityInfo() error = %v", err)
	}

	if _, err := Load(keyPath); !errors.Is(err, ErrInsecurePermissions) {
		t.Fatalf("Load() with Users read ACE error = %v, want ErrInsecurePermissions", err)
	}
}
