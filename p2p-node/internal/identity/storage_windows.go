//go:build windows

package identity

import (
	"fmt"
	"os"
	"unsafe"

	"golang.org/x/sys/windows"
)

func currentUserSID() (*windows.SID, error) {
	token := windows.GetCurrentProcessToken()
	user, err := token.GetTokenUser()
	if err != nil {
		return nil, fmt.Errorf("query current process user SID: %w", err)
	}
	return user.User.Sid, nil
}

func applyFilePermissions(path string) error {
	userSID, err := currentUserSID()
	if err != nil {
		return err
	}

	// Protected DACL ("D:P") disables inheritance and grants FILE_ALL_ACCESS solely to the current user.
	sddl := fmt.Sprintf("D:P(A;;FA;;;%s)", userSID.String())
	sd, err := windows.SecurityDescriptorFromString(sddl)
	if err != nil {
		return fmt.Errorf("build Windows security descriptor: %w", err)
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		return fmt.Errorf("extract DACL from security descriptor: %w", err)
	}

	if err := windows.SetNamedSecurityInfo(
		path,
		windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION,
		nil,
		nil,
		dacl,
		nil,
	); err != nil {
		return fmt.Errorf("apply Windows ACL to %q: %w", path, err)
	}
	return nil
}

func checkFilePermissions(_ os.FileInfo, path string) error {
	userSID, err := currentUserSID()
	if err != nil {
		return err
	}

	sd, err := windows.GetNamedSecurityInfo(
		path,
		windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION,
	)
	if err != nil {
		return fmt.Errorf("query Windows ACL for %q: %w", path, err)
	}

	dacl, defaulted, err := sd.DACL()
	if err != nil {
		return fmt.Errorf("read Windows DACL for %q: %w", path, err)
	}
	// A nil DACL grants full access to everyone.
	if dacl == nil || defaulted {
		return fmt.Errorf("%w: %q has missing or default Windows DACL", ErrInsecurePermissions, path)
	}

	for i := uint32(0); i < uint32(dacl.AceCount); i++ {
		var ace *windows.ACCESS_ALLOWED_ACE
		if err := windows.GetAce(dacl, i, &ace); err != nil {
			return fmt.Errorf("inspect Windows ACE %d for %q: %w", i, path, err)
		}
		if ace.Header.AceType != windows.ACCESS_ALLOWED_ACE_TYPE {
			continue
		}
		sid := (*windows.SID)(unsafe.Pointer(&ace.SidStart))
		if sid.Equals(userSID) ||
			sid.IsWellKnown(windows.WinLocalSystemSid) ||
			sid.IsWellKnown(windows.WinBuiltinAdministratorsSid) {
			continue
		}
		return fmt.Errorf("%w: %q grants access to unexpected Windows SID %s", ErrInsecurePermissions, path, sid.String())
	}
	return nil
}
