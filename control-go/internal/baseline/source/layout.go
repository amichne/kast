package source

import (
	"context"
	"encoding/json/v2"
	"errors"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"syscall"

	"github.com/amichne/kast/frontend/internal/wire"
)

const (
	layoutFile    = "oci-layout"
	layoutVersion = "1.0.0"
	indexFile     = "index.json"
	blobDirectory = "blobs/sha256/"
)

// local reads an OCI layout directory. The kernel resolves each name beneath the directory, so no link leaves it.
type local struct{ reference Reference }

// named returns index.json for a reference without a digest. A digest names a blob, or index.json by its own digest,
// which is what Artifact.Digest and WriteLayout return for a layout.
func (l local) named(ctx context.Context) ([]byte, error) {
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	raw, err := l.document(layoutFile)
	if err != nil {
		return nil, err
	}
	var marker wire.OciLayout
	if err := json.Unmarshal(raw, &marker); err != nil {
		return nil, reject(manifestInvalid, "%s in %s is malformed: %.200v", layoutFile, l.reference.directory, err)
	}
	if marker.ImageLayoutVersion != layoutVersion {
		return nil, reject(unsupportedVersion, "%s has the layout version %.100q", l.reference.directory, marker.ImageLayoutVersion)
	}
	if l.reference.digest != "" {
		raw, err := l.document(blobName(l.reference.digest))
		if failure, _ := errors.AsType[*Failure](err); failure == nil || failure.Observation != notFound {
			return raw, err
		}
		// Open compares the digest. Thus a changed index.json is a mismatch, not an absence.
	}
	return l.document(indexFile)
}

func (l local) document(name string) ([]byte, error) {
	file, _, err := l.file(name)
	if err != nil {
		return nil, err
	}
	defer file.Close()
	raw, err := io.ReadAll(io.LimitReader(file, maximumDocument+1))
	if err != nil {
		return nil, l.refusal(name, err)
	}
	return raw, nil
}

func (l local) open(_ context.Context, _ part, content wire.OciDescriptor, offset int64) (io.ReadCloser, error) {
	name := blobName(content.Digest)
	file, size, err := l.file(name)
	if err != nil {
		return nil, err
	}
	if size != content.Size {
		err = reject(digestMismatch, "%s has %d bytes, not %d", content.Digest, size, content.Size)
	} else if _, failure := file.Seek(offset, io.SeekStart); failure != nil {
		err = l.refusal(name, failure)
	}
	if err != nil {
		file.Close()
		return nil, err
	}
	return file, nil
}

// file opens one regular file of the layout. The open never waits for the writer of a named pipe.
func (l local) file(name string) (*os.File, int64, error) {
	root, err := os.OpenRoot(l.reference.directory)
	if err != nil {
		return nil, 0, l.refusal(".", err)
	}
	defer root.Close()
	file, err := root.OpenFile(name, os.O_RDONLY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, 0, l.refusal(name, err)
	}
	info, err := file.Stat()
	if err == nil && !info.Mode().IsRegular() {
		err = errors.New("not a regular file")
	}
	if err != nil {
		file.Close()
		return nil, 0, l.refusal(name, err)
	}
	return file, info.Size(), nil
}

// refusal reports an absent file as absence only. A link that leaves the directory, for example, is an invalid layout.
func (l local) refusal(name string, err error) error {
	observation := manifestInvalid
	switch {
	case errors.Is(err, fs.ErrNotExist):
		observation = notFound
	case errors.Is(err, fs.ErrPermission):
		observation = accessDenied
	}
	var path *fs.PathError
	if errors.As(err, &path) {
		err = path.Err
	}
	return reject(observation, "%s: %v", filepath.Join(l.reference.directory, name), err)
}

func blobName(digest string) string { return blobDirectory + strings.TrimPrefix(digest, digestPrefix) }
