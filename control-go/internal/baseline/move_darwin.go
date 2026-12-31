package baseline

import "golang.org/x/sys/unix"

// moveNew renames a directory and never replaces the target, not even an empty directory.
func moveNew(from, to string) error { return unix.RenamexNp(from, to, unix.RENAME_EXCL) }

// syncFiles starts the write of every file. macOS has no call that waits for one file system.
func syncFiles(string) error { return unix.Sync() }
