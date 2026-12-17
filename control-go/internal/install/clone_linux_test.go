//go:build linux

package install

import (
	"os"
	"path/filepath"
	"testing"

	"golang.org/x/sys/unix"
)

func TestAStoredLinuxFileSuppliesIndependentBytes(t *testing.T) {
	dir := t.TempDir()
	source, copy := filepath.Join(dir, "source"), filepath.Join(dir, "copy")
	if err := os.WriteFile(source, []byte("original"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := cloneFile(source, copy, 8); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(source, []byte("modified"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := cloneFile(source, copy, 8); err == nil {
		t.Error("copy replaced an existing destination")
	}
	if data, err := os.ReadFile(copy); err != nil || string(data) != "original" {
		t.Fatalf("copy holds %q, %v", data, err)
	}
}

func TestLinuxReuseRequiresARegularFileOfTheTargetSizeWithoutSymlinks(t *testing.T) {
	dir := t.TempDir()
	source := filepath.Join(dir, "source")
	if err := os.WriteFile(source, []byte("bytes"), 0o600); err != nil {
		t.Fatal(err)
	}
	link, parent, pipe := filepath.Join(dir, "link"), filepath.Join(dir, "parent"), filepath.Join(dir, "pipe")
	if err := os.Symlink(source, link); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(dir, parent); err != nil {
		t.Fatal(err)
	}
	if err := unix.Mkfifo(pipe, 0o600); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		path string
		size int64
	}{{link, 5}, {filepath.Join(parent, "source"), 5}, {pipe, 0}, {dir, 0}, {source, 4}, {source, 6}} {
		destination := filepath.Join(dir, "copy")
		if err := cloneFile(tc.path, destination, tc.size); err == nil || present(destination) {
			t.Fatalf("accepted %s as a %d-byte file", tc.path, tc.size)
		}
	}
}
