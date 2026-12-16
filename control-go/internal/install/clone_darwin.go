//go:build darwin

package install

import "golang.org/x/sys/unix"

// cloneFile makes an APFS clone, which shares the source's blocks until either file changes.
func cloneFile(source, destination string, _ int64) error {
	return unix.Clonefile(source, destination, unix.CLONE_NOFOLLOW)
}
