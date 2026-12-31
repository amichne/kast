package source

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strconv"
	"syscall"

	"github.com/amichne/kast/frontend/internal/wire"
)

// LayoutBlob is one layer of a new layout. Path is a finished file that nothing writes to again.
type LayoutBlob struct{ MediaType, Path string }

// WriteLayout writes a local OCI layout: an index with one manifest. It returns the digest of the index, which is what
// Open reports for "oci:DIRECTORY". The directory must not exist or be empty. It appears complete, by one rename.
//
// Success consumes each layer file. An error leaves every layer file, and no part of the layout. The error is a
// *Failure when Open would reject the content, and otherwise wraps the file system's error.
func WriteLayout(directory string, variant Variant, config []byte, layers []LayoutBlob) (digest string, err error) {
	if len(config) > maximumConfig {
		return "", reject(manifestInvalid, "the baseline manifest has %d bytes, more than %d", len(config), maximumConfig)
	}
	directory, err = filepath.Abs(directory)
	if err == nil {
		err = checkVacant(directory)
	}
	if err != nil {
		return "", fmt.Errorf("write the baseline layout: %w", err)
	}
	// The private directory holds the layout, so the layout itself gets the caller's usual permissions.
	private, err := os.MkdirTemp(filepath.Dir(directory), "."+filepath.Base(directory)+"-")
	if err != nil {
		return "", fmt.Errorf("write the baseline layout: %w", err)
	}
	defer os.RemoveAll(private)
	staged := filepath.Join(private, "layout")
	if err := os.MkdirAll(filepath.Join(staged, blobDirectory), 0o755); err != nil {
		return "", fmt.Errorf("write the baseline layout: %w", err)
	}
	if digest, err = fill(staged, variant, config, layers); err != nil {
		return "", fmt.Errorf("write the baseline layout: %w", err)
	}
	// os.Rename refuses an existing directory. The system call replaces an empty one, and only an empty one.
	if err := syscall.Rename(staged, directory); err != nil {
		return "", fmt.Errorf("write the baseline layout: %w", &os.LinkError{Op: "rename", Old: staged, New: directory, Err: err})
	}
	for _, layer := range layers {
		// The layout is complete. A file that stays costs a name, not a second copy of the bytes.
		_ = os.Remove(layer.Path)
	}
	return digest, nil
}

// checkVacant fails before the long work. The final rename decides again.
func checkVacant(directory string) error {
	entries, err := os.ReadDir(directory)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err == nil && len(entries) > 0 {
		err = &fs.PathError{Op: "create", Path: directory, Err: syscall.ENOTEMPTY}
	}
	return err
}

func fill(staged string, variant Variant, config []byte, layers []LayoutBlob) (string, error) {
	contents := make([]wire.OciDescriptor, 0, len(layers))
	for position, layer := range layers {
		content, err := stage(filepath.Join(filepath.Dir(staged), strconv.Itoa(position)), staged, layer)
		if err != nil {
			return "", err
		}
		contents = append(contents, content)
	}
	described, err := put(staged, mediaConfig, config)
	if err != nil {
		return "", err
	}
	manifest := wire.NewOciManifest(documentVersion, mediaManifest, mediaArtifact, described, contents)
	if err := checkManifest(manifest); err != nil {
		return "", err
	}
	raw, err := json.Marshal(manifest)
	if err != nil {
		return "", err
	}
	entry, err := put(staged, mediaManifest, raw)
	if err != nil {
		return "", err
	}
	entry.Annotations = &map[string]string{platformAnnotation: variant.Platform, storeRootAnnotation: variant.StoreRoot}
	index, err := json.Marshal(wire.NewOciIndex(documentVersion, mediaIndex, []wire.OciDescriptor{entry}), json.Deterministic(true))
	if err != nil {
		return "", err
	}
	marker, err := json.Marshal(wire.NewOciLayout(layoutVersion))
	if err != nil {
		return "", err
	}
	return digestOf(index), errors.Join(
		os.WriteFile(filepath.Join(staged, indexFile), index, 0o644),
		os.WriteFile(filepath.Join(staged, layoutFile), marker, 0o644))
}

func put(staged, mediaType string, raw []byte) (wire.OciDescriptor, error) {
	digest := digestOf(raw)
	return wire.NewOciDescriptor(wire.OciDescriptorMediaType(mediaType), wire.OciDescriptorDigest(digest), int64(len(raw))),
		os.WriteFile(filepath.Join(staged, blobName(digest)), raw, 0o644)
}

// stage gives a layer file the second name incoming, digests those bytes, and moves that name into the layout. A link costs no copy
// and lets a failure leave the caller's file. Another file system needs the copy.
func stage(incoming, staged string, layer LayoutBlob) (content wire.OciDescriptor, err error) {
	info, err := os.Lstat(layer.Path)
	if err != nil {
		return content, err
	}
	if !info.Mode().IsRegular() {
		return content, &fs.PathError{Op: "read", Path: layer.Path, Err: errors.New("not a regular file")}
	}
	if os.Link(layer.Path, incoming) != nil {
		if err := duplicate(layer.Path, incoming); err != nil {
			return content, err
		}
	}
	file, err := os.Open(incoming)
	if err != nil {
		return content, err
	}
	defer file.Close()
	hash := sha256.New()
	size, err := io.Copy(hash, file)
	if err != nil {
		return content, err
	}
	digest := digestPrefix + hex.EncodeToString(hash.Sum(nil))
	return wire.NewOciDescriptor(wire.OciDescriptorMediaType(layer.MediaType), wire.OciDescriptorDigest(digest), size),
		os.Rename(incoming, filepath.Join(staged, blobName(digest)))
}

func duplicate(source, target string) error {
	in, err := os.Open(source)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.OpenFile(target, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o644)
	if err != nil {
		return err
	}
	_, err = io.Copy(out, in)
	return errors.Join(err, out.Close())
}
