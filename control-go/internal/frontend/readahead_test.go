package frontend

import (
	"errors"
	"os"
	"path/filepath"
	"slices"
	"testing"
)

func TestOnlyTheCoordinatorReadsTheLibrariesOfTheIdeAhead(t *testing.T) {
	java := filepath.Join("/runtimes/abc", "host/jbr")
	both := []string{"/kast/lib", "/runtimes/abc/host/jbr"}
	for entry, want := range map[string][]string{
		"management": both,
		"query":      both,
		"service":    append(slices.Clone(both), "/runtimes/abc/host/lib"),
	} {
		if got := programFiles("/kast", java, invocation{entry: entry}); !slices.Equal(got, want) {
			t.Errorf("%s: %v, not %v", entry, got, want)
		}
	}
}

func TestReadAheadAsksForEachByteOfEachRegularFileOnce(t *testing.T) {
	first, second := t.TempDir(), t.TempDir()
	outside := filepath.Join(t.TempDir(), "outside.jar")
	sizes := map[string]int64{
		filepath.Join(first, "empty.jar"):        0,
		filepath.Join(first, "nested/small.jar"): 5,
		filepath.Join(second, "large.jar"):       2*readAheadWindow + 7,
		outside:                                  9,
	}
	for path, size := range sizes {
		if err := errors.Join(os.MkdirAll(filepath.Dir(path), 0o700), os.WriteFile(path, make([]byte, size), 0o600)); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.Symlink(outside, filepath.Join(first, "link.jar")); err != nil {
		t.Fatal(err)
	}
	type window struct {
		name           string
		offset, length int64
	}
	var asked []window
	readAhead([]string{first, filepath.Join(first, "absent"), second}, func(file *os.File, offset, length int64) error {
		asked = append(asked, window{filepath.Base(file.Name()), offset, length})
		return nil
	})
	want := []window{
		{"small.jar", 0, 5},
		{"large.jar", 0, readAheadWindow},
		{"large.jar", readAheadWindow, readAheadWindow},
		{"large.jar", 2 * readAheadWindow, 7},
	}
	if !slices.Equal(asked, want) {
		t.Fatalf("asked for %v, not %v", asked, want)
	}
}

func TestAFileThatRefusesAdviceDoesNotStopTheOthers(t *testing.T) {
	directory := t.TempDir()
	for _, name := range []string{"a.jar", "b.jar"} {
		if err := os.WriteFile(filepath.Join(directory, name), make([]byte, 2*readAheadWindow), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	var asked []string
	readAhead([]string{directory}, func(file *os.File, _, _ int64) error {
		asked = append(asked, filepath.Base(file.Name()))
		return errors.ErrUnsupported
	})
	if !slices.Equal(asked, []string{"a.jar", "b.jar"}) {
		t.Fatalf("asked %v", asked)
	}
}
