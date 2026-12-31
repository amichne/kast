package baseline

import (
	"os"

	"golang.org/x/sys/unix"
)

// moveNew renames a directory and never replaces the target, not even an empty directory.
func moveNew(from, to string) error {
	return unix.Renameat2(unix.AT_FDCWD, from, unix.AT_FDCWD, to, unix.RENAME_NOREPLACE)
}

// syncFiles makes every file beneath path durable, together with the rest of its file system.
func syncFiles(path string) error {
	directory, err := os.Open(path)
	if err != nil {
		return err
	}
	defer directory.Close()
	return unix.Syncfs(int(directory.Fd()))
}
