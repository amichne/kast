package source

import (
	"bytes"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

func plant(t *testing.T, path string, content []byte) string {
	t.Helper()
	if err := os.WriteFile(path, content, 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

// written is a layout with two layers in a parent of its own.
func written(t *testing.T) (directory, digest string) {
	t.Helper()
	directory = filepath.Join(t.TempDir(), "layout")
	digest, err := WriteLayout(directory, here, []byte("config"), layerFiles(t))
	if err != nil {
		t.Fatal(err)
	}
	return directory, digest
}

func layerFiles(t *testing.T) []LayoutBlob {
	files := t.TempDir()
	return []LayoutBlob{{mediaGradle, plant(t, filepath.Join(files, "a"), jars)}, {"application/x", plant(t, filepath.Join(files, "b"), []byte("index"))}}
}

func names(t *testing.T, directory string) []string {
	t.Helper()
	entries, err := os.ReadDir(directory)
	if err != nil {
		t.Fatal(err)
	}
	var found []string
	for _, entry := range entries {
		found = append(found, entry.Name())
	}
	return found
}

func TestAWrittenLayoutOpens(t *testing.T) {
	directory, digest := written(t)
	if found := names(t, directory); !slices.Equal(found, []string{"blobs", "index.json", "oci-layout"}) {
		t.Errorf("the layout holds %v", found)
	}
	if found := names(t, filepath.Dir(directory)); len(found) != 1 {
		t.Errorf("beside the layout: %v", found)
	}
	client := newSite(t).client()
	named := parse(t, "oci:"+directory)
	// The value to pin opens the same baseline.
	for _, reference := range []Reference{named, named.At(digest)} {
		artifact := open(t, client, reference)
		layers := artifact.Layers()
		if artifact.Digest() != digest || string(artifact.Config()) != "config" || len(layers) != 2 ||
			layers[0].MediaType != mediaGradle || layers[1].MediaType != "application/x" {
			t.Fatalf("%s, %q, %v", artifact.Digest(), artifact.Config(), layers)
		}
		for index, want := range [][]byte{jars, []byte("index")} {
			if raw, err := fetch(t.Context(), artifact, layers[index].Digest); err != nil || !bytes.Equal(raw, want) {
				t.Errorf("layer %d: %d bytes, %v", index, len(raw), err)
			}
		}
	}
}

func TestALayoutDigestCanNameItsManifest(t *testing.T) {
	directory, _ := written(t)
	for _, name := range names(t, filepath.Join(directory, blobDirectory)) {
		raw, err := os.ReadFile(filepath.Join(directory, blobDirectory, name))
		if err != nil {
			t.Fatal(err)
		}
		if bytes.Contains(raw, []byte(`"mediaType":"`+mediaManifest)) {
			artifact := open(t, newSite(t).client(), parse(t, "oci:"+directory+"@sha256:"+name))
			if artifact.Digest() != digestPrefix+name || string(artifact.Config()) != "config" {
				t.Errorf("%s, %q", artifact.Digest(), artifact.Config())
			}
			return
		}
	}
	t.Fatal("the layout has no manifest")
}

func TestAChangedLayoutIsNamed(t *testing.T) {
	blob := func(directory string, content []byte) string {
		return filepath.Join(directory, blobName(digestOf(content)))
	}
	remove := func(t *testing.T, path string) {
		if err := os.Remove(path); err != nil {
			t.Fatal(err)
		}
	}
	for name, test := range map[string]struct {
		pinned bool
		change func(t *testing.T, directory string)
		want   wire.BaselineObservation
	}{
		"nothing changed": {true, func(*testing.T, string) {}, ""},
		"no marker":       {false, func(t *testing.T, d string) { remove(t, filepath.Join(d, "oci-layout")) }, notFound},
		"no index":        {false, func(t *testing.T, d string) { remove(t, filepath.Join(d, "index.json")) }, notFound},
		"no blob":         {false, func(t *testing.T, d string) { remove(t, blob(d, jars)) }, notFound},
		"another layout": {false, func(t *testing.T, d string) {
			plant(t, filepath.Join(d, "oci-layout"), []byte(`{"imageLayoutVersion":"2.0.0"}`))
		}, unsupportedVersion},
		"a broken marker": {false, func(t *testing.T, d string) { plant(t, filepath.Join(d, "oci-layout"), []byte(`{`)) }, manifestInvalid},
		"an oversized index": {false, func(t *testing.T, d string) {
			plant(t, filepath.Join(d, "index.json"), make([]byte, maximumDocument+1))
		}, manifestInvalid},
		"another pinned index": {true, func(t *testing.T, d string) { plant(t, filepath.Join(d, "index.json"), []byte(`{}`)) }, digestMismatch},
		"other bytes":          {false, func(t *testing.T, d string) { plant(t, blob(d, jars), bytes.ToUpper(jars)) }, digestMismatch},
		"a shorter blob":       {false, func(t *testing.T, d string) { plant(t, blob(d, jars), jars[1:]) }, digestMismatch},
		"a longer blob":        {false, func(t *testing.T, d string) { plant(t, blob(d, jars), append(bytes.Clone(jars), 1)) }, digestMismatch},
		"another config":       {false, func(t *testing.T, d string) { plant(t, blob(d, []byte("config")), []byte("gifnoc")) }, digestMismatch},
		"a link to the bytes": {false, func(t *testing.T, d string) {
			remove(t, blob(d, jars))
			if err := os.Symlink(plant(t, filepath.Join(t.TempDir(), "x"), jars), blob(d, jars)); err != nil {
				t.Fatal(err)
			}
		}, manifestInvalid},
		"a pipe": {false, func(t *testing.T, d string) {
			remove(t, blob(d, jars))
			if err := syscall.Mkfifo(blob(d, jars), 0o600); err != nil {
				t.Fatal(err)
			}
		}, manifestInvalid},
	} {
		t.Run(name, func(t *testing.T) {
			directory, digest := written(t)
			test.change(t, directory)
			reference := parse(t, "oci:"+directory)
			if test.pinned {
				reference = reference.At(digest)
			}
			client := newSite(t).client()
			client.Pause = func(time.Duration) { t.Error("another attempt cannot change a local file") }
			artifact, err := client.Open(t.Context(), reference, here)
			if err == nil {
				_, err = fetch(t.Context(), artifact, digestOf(jars))
			}
			if test.want != "" {
				expect(t, err, test.want)
			} else if err != nil {
				t.Fatal(err)
			}
		})
	}
	_, err := newSite(t).client().Open(t.Context(), parse(t, "oci:"+filepath.Join(t.TempDir(), "absent")), here)
	expect(t, err, notFound)
}

func TestALayoutReplacesOnlyAnEmptyDirectory(t *testing.T) {
	directory := t.TempDir()
	if _, err := WriteLayout(directory, here, []byte("config"), layerFiles(t)); err != nil {
		t.Fatal(err)
	}
	open(t, newSite(t).client(), parse(t, "oci:"+directory))
	before := names(t, directory)
	if _, err := WriteLayout(directory, here, []byte("other"), layerFiles(t)); !errors.Is(err, syscall.ENOTEMPTY) {
		t.Errorf("a second layout: %v", err)
	}
	if !slices.Equal(names(t, directory), before) {
		t.Errorf("the first layout became %v", names(t, directory))
	}
	if _, err := WriteLayout(plant(t, filepath.Join(t.TempDir(), "file"), nil), here, nil, layerFiles(t)); err == nil {
		t.Error("a layout replaced a file")
	}
}

func TestARejectedLayoutLeavesNothing(t *testing.T) {
	for name, test := range map[string]struct {
		config []byte
		change func(t *testing.T, layers []LayoutBlob) []LayoutBlob
		check  func(t *testing.T, err error)
	}{
		"an absent layer": {[]byte("config"), func(_ *testing.T, layers []LayoutBlob) []LayoutBlob {
			return append(layers, LayoutBlob{mediaGradle, layers[0].Path + "-absent"})
		}, func(t *testing.T, err error) {
			if !errors.Is(err, fs.ErrNotExist) {
				t.Error(err)
			}
		}},
		"a link as a layer": {[]byte("config"), func(t *testing.T, layers []LayoutBlob) []LayoutBlob {
			link := filepath.Join(t.TempDir(), "link")
			if err := os.Symlink(layers[0].Path, link); err != nil {
				t.Fatal(err)
			}
			return []LayoutBlob{layers[1], {mediaGradle, link}}
		}, func(t *testing.T, err error) {
			if err == nil {
				t.Error("no error")
			}
		}},
		"the same layer twice": {[]byte("config"), func(_ *testing.T, layers []LayoutBlob) []LayoutBlob {
			return append([]LayoutBlob{layers[0]}, layers...)
		}, func(t *testing.T, err error) { expect(t, err, manifestInvalid) }},
		"no layer": {[]byte("config"), func(*testing.T, []LayoutBlob) []LayoutBlob { return nil },
			func(t *testing.T, err error) { expect(t, err, manifestInvalid) }},
		"an oversized config": {make([]byte, maximumConfig+1), func(_ *testing.T, layers []LayoutBlob) []LayoutBlob { return layers },
			func(t *testing.T, err error) { expect(t, err, manifestInvalid) }},
	} {
		t.Run(name, func(t *testing.T) {
			parent, layers := t.TempDir(), layerFiles(t)
			digest, err := WriteLayout(filepath.Join(parent, "layout"), here, test.config, test.change(t, slices.Clone(layers)))
			test.check(t, err)
			if left := names(t, parent); len(left) != 0 || digest != "" {
				t.Errorf("%v and the digest %q stayed", left, digest)
			}
			if raw, err := os.ReadFile(layers[0].Path); err != nil || !bytes.Equal(raw, jars) {
				t.Errorf("the caller's file: %d bytes, %v", len(raw), err)
			}
		})
	}
}

func TestALayerCanComeFromAnotherFileSystem(t *testing.T) {
	directory := t.TempDir()
	source, target := plant(t, filepath.Join(directory, "source"), jars), filepath.Join(directory, "target")
	if err := duplicate(source, target); err != nil {
		t.Fatal(err)
	}
	if raw, err := os.ReadFile(target); err != nil || !bytes.Equal(raw, jars) {
		t.Errorf("%d bytes, %v", len(raw), err)
	}
	if err := duplicate(source, target); err == nil || strings.Contains(err.Error(), "nil") {
		t.Errorf("a copy replaced a file: %v", err)
	}
}
