package archive

import (
	"archive/tar"
	"bufio"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"errors"
	"hash"
	"io"
	"io/fs"
	"math"
	"os"
	"path"
	"slices"
	"strings"
	"syscall"
)

// maximumFraming bounds what an entry adds to its content: two headers, their padding, and PAX records with the
// longest path and target.
const maximumFraming = 10 << 10

// tarTrailer is the length of the two zero blocks that end an archive.
const tarTrailer = 1024

// Extract writes the component from r beneath staging, which must exist, and returns what it wrote.
//
// The caller compares Content with the manifest. Several components can extract into one staging directory at once, but
// the component's own root must not exist. Entries take their archived mode, files their archived time, and the parents
// of the root are private to the user. Nothing is synced to the disk.
//
// The limits are the declared totals. More stops the extraction before the excess is written, and fewer is malformed.
//
// When Extract fails, staging holds a partial component. The caller deletes staging. A read of r that blocks does not
// end with ctx, so the caller closes r to stop it.
func Extract(ctx context.Context, r io.Reader, staging string, s Selection, limits Limits) (Summary, error) {
	if s.root == "" {
		return Summary{}, reject(SelectionInvalid, "", "no component is selected")
	}
	root, err := os.OpenRoot(staging)
	if err != nil {
		return Summary{}, reject(StorageUnwritable, "", "%v", err)
	}
	defer root.Close()
	source := &faultReader{source: r}
	buffered := bufio.NewReaderSize(source, copyBytes)
	x := extractor{
		ctx: ctx, selection: s, limits: limits, staging: root, source: source,
		kinds: map[string]kind{}, hash: sha256.New(), buffer: make([]byte, copyBytes),
	}
	defer x.close()
	compressed, err := gzip.NewReader(buffered)
	if err != nil {
		return Summary{}, x.unread("", err)
	}
	compressed.Multistream(false)
	x.expanded = &boundedReader{source: interruptible{ctx, compressed}, left: framedLimit(limits)}
	if err := x.members(); err != nil {
		return Summary{}, err
	}
	if err := x.completeJdks(); err != nil {
		return Summary{}, err
	}
	// The read to the end also compares the checksum of the gzip stream.
	if n, err := io.ReadFull(x.expanded, make([]byte, 1)); n != 0 {
		return Summary{}, reject(MalformedArchive, "", "data follows the end of the archive")
	} else if err != io.EOF {
		return Summary{}, x.unread("", err)
	}
	if _, err := buffered.ReadByte(); err == nil {
		return Summary{}, reject(MalformedArchive, "", "data follows the end of the gzip stream")
	} else if err != io.EOF {
		return Summary{}, x.unread("", err)
	}
	if x.written != limits.ExpandedBytes || int64(len(x.entries)) != limits.Entries {
		return Summary{}, reject(MalformedArchive, "", "it holds %d bytes in %d entries, and its manifest declares %d in %d",
			x.written, len(x.entries), limits.ExpandedBytes, limits.Entries)
	}
	if err := x.finish(); err != nil {
		return Summary{}, err
	}
	return summarize(x.entries, x.written), nil
}

type extractor struct {
	ctx       context.Context
	selection Selection
	limits    Limits
	staging   *os.Root
	source    *faultReader
	expanded  *boundedReader
	// component is the created root of the component, or nil before its entry.
	component *os.Root
	kinds     map[string]kind
	entries   []entry
	written   int64
	hash      hash.Hash
	buffer    []byte
}

func (x *extractor) close() {
	if x.component != nil {
		x.component.Close()
	}
}

// members admits and writes every directory and file. It only admits the links.
func (x *extractor) members() error {
	archive := tar.NewReader(x.expanded)
	var padding int64
	for {
		start := x.expanded.read
		header, err := archive.Next()
		if err == io.EOF {
			// The tar reader also accepts an archive that lacks its trailer, or extended records without an entry.
			if x.expanded.read-start != padding+tarTrailer {
				return reject(MalformedArchive, "", "it does not end as an archive")
			}
			if x.component == nil {
				return reject(MalformedArchive, "", "it does not hold %s", x.selection.root)
			}
			return nil
		}
		if errors.Is(err, tar.ErrInsecurePath) {
			return reject(UnsafePath, header.Name, "it leaves the directory")
		}
		if err != nil {
			return x.unread("", err)
		}
		entry, err := x.admit(header)
		if err != nil {
			return err
		}
		x.kinds[entry.path] = entry.kind
		if err := x.write(archive, &entry, header); err != nil {
			return err
		}
		x.entries = append(x.entries, entry)
		padding = -entry.size & 511
	}
}

// admit decides about one header before anything is written for it.
func (x *extractor) admit(header *tar.Header) (entry, error) {
	admitted := entry{path: header.Name, mode: uint32(header.Mode), size: header.Size}
	switch header.Typeflag {
	case tar.TypeDir:
		admitted.kind, admitted.path = directoryKind, strings.TrimSuffix(header.Name, "/")
	case tar.TypeReg:
		admitted.kind = fileKind
	case tar.TypeSymlink:
		admitted.kind, admitted.target = linkKind, header.Linkname
	default:
		return entry{}, reject(ForbiddenType, header.Name, "its type is %q", header.Typeflag)
	}
	for record := range header.PAXRecords {
		switch {
		case strings.HasPrefix(record, "GNU.sparse."):
			return entry{}, reject(ForbiddenType, header.Name, "it is a sparse file")
		case record != "path" && record != "linkpath" && record != "size" && record != "mtime":
			return entry{}, reject(MalformedArchive, header.Name, "it has the unexpected record %.64q", record)
		}
	}
	name := admitted.path
	if !safePath(name) {
		return entry{}, reject(UnsafePath, name, "it is not a plain relative path")
	}
	above := strings.HasPrefix(x.selection.root, name+"/")
	if !above && !x.selection.contains(name) {
		return entry{}, reject(OutsideSelection, name, "only %s is expected", x.selection.root)
	}
	if (above || name == x.selection.root) && admitted.kind != directoryKind {
		return entry{}, reject(ForbiddenType, name, "it must be a directory")
	}
	if reason := x.selection.omitted(name); admitted.kind == fileKind && reason != "" {
		return entry{}, reject(OutsideSelection, name, "%s", reason)
	}
	if header.Mode&^permitted != 0 || (admitted.kind == linkKind && header.Mode != linkMode) {
		return entry{}, reject(ForbiddenMode, name, "its mode is %#o", header.Mode)
	}
	if missing := usable(admitted.kind) &^ uint32(header.Mode); missing != 0 {
		return entry{}, reject(ForbiddenMode, name, "its owner cannot use the mode %#o", header.Mode)
	}
	if !above && name != x.selection.root {
		if reason := x.selection.foreign(name); reason != "" {
			return entry{}, reject(OutsideSelection, name, "%s", reason)
		}
		if reason := x.selection.private(name, admitted.kind == linkKind); reason != "" {
			return entry{}, reject(OutsideSelection, name, "%s", reason)
		}
	}
	if x.selection.isJdk(name) && admitted.kind != directoryKind {
		return entry{}, reject(OutsideSelection, name, "it is not the directory of a JDK")
	}
	if x.kinds[name] != 0 {
		return entry{}, reject(DuplicateEntry, name, "it is in the archive twice")
	}
	if !above && name != x.selection.root {
		if err := x.beneathDirectory(name); err != nil {
			return entry{}, err
		}
	}
	if admitted.kind == linkKind {
		if err := x.selection.admitLink(name, admitted.target); err != nil {
			return entry{}, err
		}
	}
	if admitted.kind != fileKind && admitted.size != 0 {
		return entry{}, reject(MalformedArchive, name, "only a file has content")
	}
	if int64(len(x.entries)) >= x.limits.Entries {
		return entry{}, reject(TooManyEntries, name, "the manifest declares %d entries", x.limits.Entries)
	}
	if admitted.size > x.limits.ExpandedBytes-x.written {
		return entry{}, reject(TooManyBytes, name, "the manifest declares %d bytes", x.limits.ExpandedBytes)
	}
	return admitted, nil
}

// completeJdks requires the marker of Gradle in each JDK, as Pack does.
func (x *extractor) completeJdks() error {
	marked := map[string]bool{}
	for _, entry := range x.entries {
		if entry.kind == fileKind {
			marked[x.selection.marksJdk(entry.path)] = true
		}
	}
	for _, entry := range x.entries {
		if x.selection.isJdk(entry.path) && !marked[entry.path] {
			return reject(OutsideSelection, entry.path, "Gradle did not complete this JDK")
		}
	}
	return nil
}

// usable are the bits that an entry of this kind must have.
func usable(kind kind) uint32 {
	switch kind {
	case directoryKind:
		return usableDirectory
	case fileKind:
		return usableFile
	case linkKind:
		return linkMode
	}
	return 0
}

// beneathDirectory requires that the entry's directory came first, as Pack writes it. No entry can then lie beneath a
// file or a link, and no directory exists that the content digest does not cover.
func (x *extractor) beneathDirectory(name string) error {
	parent := path.Dir(name)
	if x.kinds[parent] == directoryKind {
		return nil
	}
	for above := parent; above != "."; above = path.Dir(above) {
		if found := x.kinds[above]; found == fileKind || found == linkKind {
			return reject(BeneathNonDirectory, name, "%.512q is not a directory", above)
		}
	}
	return reject(MalformedArchive, name, "it comes before its directory")
}

func (x *extractor) write(archive io.Reader, admitted *entry, header *tar.Header) error {
	name := x.selection.relative(admitted.path)
	switch {
	case admitted.kind == linkKind || !x.selection.contains(admitted.path):
		// Links follow every file, so that no file is written through one. The root brings its parents.
		return nil
	case admitted.path == x.selection.root:
		return x.createRoot()
	case admitted.kind == directoryKind:
		// The archived mode can forbid the entries that follow, so it comes last.
		if err := x.component.Mkdir(name, 0o700); err != nil {
			return reject(StorageUnwritable, admitted.path, "%v", err)
		}
		return nil
	}
	file, err := x.component.OpenFile(name, os.O_WRONLY|os.O_CREATE|os.O_EXCL|syscall.O_NOFOLLOW, 0o600)
	if err != nil {
		return reject(StorageUnwritable, admitted.path, "%v", err)
	}
	x.hash.Reset()
	_, readErr, writeErr := transfer(file, archive, x.hash, x.buffer)
	if readErr == nil && writeErr == nil {
		writeErr = file.Chmod(fs.FileMode(admitted.mode))
	}
	writeErr = errors.Join(writeErr, file.Close())
	if readErr != nil {
		return x.unread(admitted.path, readErr)
	}
	if writeErr == nil {
		writeErr = x.component.Chtimes(name, header.ModTime, header.ModTime)
	}
	if writeErr != nil {
		return reject(StorageUnwritable, admitted.path, "%v", writeErr)
	}
	x.hash.Sum(admitted.digest[:0])
	x.written += admitted.size
	return nil
}

// createRoot shares the parents with other components, but never the root itself.
func (x *extractor) createRoot() error {
	for _, parent := range x.selection.parents() {
		if err := x.staging.Mkdir(parent, 0o700); err != nil && !errors.Is(err, fs.ErrExist) {
			return reject(StorageUnwritable, parent, "%v", err)
		}
		if info, err := x.staging.Lstat(parent); err != nil {
			return reject(StorageUnwritable, parent, "%v", err)
		} else if !info.IsDir() {
			return reject(TargetOccupied, parent, "the staging directory holds another type of entry there")
		}
	}
	root := x.selection.root
	if err := x.staging.Mkdir(root, 0o700); errors.Is(err, fs.ErrExist) {
		return reject(TargetOccupied, root, "the staging directory already holds it")
	} else if err != nil {
		return reject(StorageUnwritable, root, "%v", err)
	}
	component, err := x.staging.OpenRoot(root)
	if err != nil {
		return reject(StorageUnwritable, root, "%v", err)
	}
	x.component = component
	return nil
}

// finish creates the links, then gives each directory its mode. A directory comes after everything below it.
func (x *extractor) finish() error {
	for _, link := range x.entries {
		if link.kind != linkKind {
			continue
		}
		if err := interrupted(x.ctx); err != nil {
			return err
		}
		if err := x.component.Symlink(link.target, x.selection.relative(link.path)); err != nil {
			return reject(StorageUnwritable, link.path, "%v", err)
		}
	}
	for _, directory := range slices.Backward(x.entries) {
		if directory.kind != directoryKind || !x.selection.contains(directory.path) {
			continue
		}
		if err := interrupted(x.ctx); err != nil {
			return err
		}
		if err := x.component.Chmod(x.selection.relative(directory.path), fs.FileMode(directory.mode)); err != nil {
			return reject(StorageUnwritable, directory.path, "%v", err)
		}
	}
	return nil
}

// unread names the cause of a failed read: a limit or an interruption, the source, or else the bytes themselves.
func (x *extractor) unread(name string, err error) error {
	var rejection *Rejection
	if errors.As(err, &rejection) {
		return err
	}
	if x.source.fault != nil {
		return reject(SourceUnreadable, name, "%v", x.source.fault)
	}
	return reject(MalformedArchive, name, "%v", err)
}

// framedLimit is the longest tar stream of a component within the limits. It ends a stream of headers that never
// reaches an entry, which the tar reader would follow without return.
func framedLimit(limits Limits) int64 {
	if limits.Entries > (math.MaxInt64-tarTrailer)/maximumFraming {
		return math.MaxInt64
	}
	framing := max(limits.Entries, 0)*maximumFraming + tarTrailer
	if limits.ExpandedBytes > math.MaxInt64-framing {
		return math.MaxInt64
	}
	return max(limits.ExpandedBytes, 0) + framing
}

// boundedReader refuses to read past its limit, and counts what it read.
type boundedReader struct {
	source     io.Reader
	left, read int64
}

func (b *boundedReader) Read(buffer []byte) (int, error) {
	if len(buffer) == 0 {
		return 0, nil
	}
	if b.left <= 0 {
		return 0, reject(TooManyBytes, "", "the archive is longer than its manifest allows")
	}
	n, err := b.source.Read(buffer[:min(int64(len(buffer)), b.left)])
	b.left -= int64(n)
	b.read += int64(n)
	return n, err
}

// faultReader remembers why the source failed, which decompression does not report apart from bad data.
type faultReader struct {
	source io.Reader
	fault  error
}

func (f *faultReader) Read(buffer []byte) (int, error) {
	n, err := f.source.Read(buffer)
	if err != nil && err != io.EOF {
		f.fault = err
	}
	return n, err
}
