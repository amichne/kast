//go:build darwin

package install

import (
	"os"
	"path/filepath"
	"testing"
)

func TestAnApfsCloneHoldsTheSourceBytesAndNeverReplacesAFile(t *testing.T) {
	directory := t.TempDir()
	source := filepath.Join(directory, "source")
	if err := os.WriteFile(source, []byte("bytes"), 0o444); err != nil {
		t.Fatal(err)
	}
	clone := filepath.Join(directory, "clone")
	if err := cloneFile(source, clone, 5); err != nil {
		t.Fatal(err)
	}
	kept := filepath.Join(directory, "kept")
	if err := os.WriteFile(kept, []byte("kept"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := cloneFile(source, kept, 5); err == nil {
		t.Error("a clone replaced an existing file")
	}
	if data, err := os.ReadFile(clone); err != nil || string(data) != "bytes" {
		t.Errorf("clone holds %q, %v", data, err)
	}
	if data, err := os.ReadFile(kept); err != nil || string(data) != "kept" {
		t.Errorf("kept holds %q, %v", data, err)
	}
}
