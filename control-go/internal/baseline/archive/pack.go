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
	"os"
	"slices"
	"strings"
	"time"
)

// directoryTime is the time of each archived directory. The real one records when the cache was filled, not what it
// holds, and Extract does not restore it.
var directoryTime = time.Unix(0, 0)

// Pack writes the component beneath home to w. The same tree gives the same bytes from the same Go release.
//
// The archive holds the component's root and what is below it, but not the parents of the root. Files keep their
// modification time to the nanosecond, because the IDE recognizes an unchanged library by its size and time. An entry
// that Extract would refuse fails here by name. The caller discards what w received when Pack fails.
func Pack(ctx context.Context, w io.Writer, home string, s Selection) (Summary, error) {
	if s.root == "" {
		return Summary{}, reject(SelectionInvalid, "", "no component is selected")
	}
	component, err := openComponent(home, s)
	if err != nil {
		return Summary{}, err
	}
	defer component.Close()
	buffered := bufio.NewWriterSize(w, copyBytes)
	compressed := gzip.NewWriter(buffered)
	p := packer{
		ctx: ctx, selection: s, component: component, archive: tar.NewWriter(compressed),
		hash: sha256.New(), buffer: make([]byte, copyBytes),
	}
	if err := p.directory(s.root); err != nil {
		return Summary{}, err
	}
	if err := errors.Join(p.archive.Close(), compressed.Close(), buffered.Flush()); err != nil {
		return Summary{}, reject(StorageUnwritable, "", "%v", err)
	}
	return summarize(p.entries, p.expanded), nil
}

// openComponent opens the root of the component, which no link may replace on the way.
func openComponent(home string, s Selection) (*os.Root, error) {
	above, err := os.OpenRoot(home)
	if err != nil {
		return nil, unread(s.root, err)
	}
	defer above.Close()
	for _, name := range append(s.parents(), s.root) {
		info, err := above.Lstat(name)
		if err != nil {
			return nil, unread(s.root, err)
		}
		if !info.IsDir() {
			return nil, reject(ForbiddenType, name, "it is not a directory but %v", info.Mode().Type())
		}
	}
	component, err := above.OpenRoot(s.root)
	if err != nil {
		return nil, unread(s.root, err)
	}
	return component, nil
}

func unread(name string, err error) error {
	if errors.Is(err, fs.ErrNotExist) {
		return reject(ComponentAbsent, name, "%v", err)
	}
	return reject(SourceUnreadable, name, "%v", err)
}

type packer struct {
	ctx       context.Context
	selection Selection
	component *os.Root
	archive   *tar.Writer
	hash      hash.Hash
	buffer    []byte
	entries   []entry
	expanded  int64
}

// directory writes the directory, then what it holds in name order.
func (p *packer) directory(name string) error {
	info, children, err := p.list(name)
	if err != nil {
		return reject(SourceUnreadable, name, "%v", err)
	}
	if err := p.header(entry{path: name, kind: directoryKind, mode: permissions(info) | usableDirectory}, directoryTime); err != nil {
		return err
	}
	for _, child := range children {
		if err := p.child(name+"/"+child.Name(), child.Type()); err != nil {
			return err
		}
	}
	return nil
}

// list closes the directory before the walk descends, so that depth costs no open files.
func (p *packer) list(name string) (fs.FileInfo, []fs.DirEntry, error) {
	directory, err := p.component.Open(p.selection.relative(name))
	if err != nil {
		return nil, nil, err
	}
	defer directory.Close()
	info, err := directory.Stat()
	if err != nil {
		return nil, nil, err
	}
	children, err := directory.ReadDir(-1)
	slices.SortFunc(children, func(a, b fs.DirEntry) int { return strings.Compare(a.Name(), b.Name()) })
	return info, children, err
}

func (p *packer) child(name string, mode fs.FileMode) error {
	if mode.IsRegular() && p.selection.omitted(name) != "" {
		return nil
	}
	if p.selection.foreign(name) != "" {
		return nil
	}
	if p.selection.isJdk(name) {
		if complete, err := p.completeJdk(name, mode); err != nil || !complete {
			return err
		}
	}
	if !safePath(name) {
		return reject(UnsafePath, name, "an archive cannot carry this name")
	}
	if reason := p.selection.private(name, mode&fs.ModeSymlink != 0); reason != "" {
		return reject(OutsideSelection, name, "%s", reason)
	}
	switch mode {
	case 0:
		return p.file(name)
	case fs.ModeDir:
		return p.directory(name)
	case fs.ModeSymlink:
		target, err := p.component.Readlink(p.selection.relative(name))
		if err != nil {
			return reject(SourceUnreadable, name, "%v", err)
		}
		if err := p.selection.admitLink(name, target); err != nil {
			return err
		}
		return p.header(entry{path: name, kind: linkKind, mode: linkMode, target: target}, directoryTime)
	default:
		return reject(ForbiddenType, name, "it is %v", mode)
	}
}

// completeJdk looks for the marker of Gradle where marksJdk accepts it.
func (p *packer) completeJdk(name string, mode fs.FileMode) (bool, error) {
	if mode != fs.ModeDir {
		return false, nil
	}
	_, children, err := p.list(name)
	if err != nil {
		return false, reject(SourceUnreadable, name, "%v", err)
	}
	markers := []string{name + "/" + jdkMarker}
	for _, child := range children {
		if child.IsDir() {
			markers = append(markers, name+"/"+child.Name()+"/"+olderJdkMarker)
		}
	}
	for _, marker := range markers {
		info, err := p.component.Lstat(p.selection.relative(marker))
		if err != nil && !errors.Is(err, fs.ErrNotExist) {
			return false, reject(SourceUnreadable, marker, "%v", err)
		}
		if err == nil && info.Mode().IsRegular() {
			return true, nil
		}
	}
	return false, nil
}

func (p *packer) file(name string) error {
	source, err := p.component.Open(p.selection.relative(name))
	if err != nil {
		return reject(SourceUnreadable, name, "%v", err)
	}
	defer source.Close()
	info, err := source.Stat()
	if err != nil {
		return reject(SourceUnreadable, name, "%v", err)
	}
	if !info.Mode().IsRegular() {
		return reject(SourceUnreadable, name, "it was replaced while it was read")
	}
	file := entry{path: name, kind: fileKind, mode: permissions(info) | usableFile, size: info.Size()}
	if err := p.header(file, info.ModTime()); err != nil {
		return err
	}
	p.hash.Reset()
	count, readErr, writeErr := transfer(p.archive, interruptible{p.ctx, io.LimitReader(source, file.size)}, p.hash, p.buffer)
	if err := interrupted(p.ctx); err != nil {
		return err
	}
	if readErr != nil {
		return reject(SourceUnreadable, name, "%v", readErr)
	}
	if writeErr != nil {
		return reject(StorageUnwritable, name, "%v", writeErr)
	}
	// A build that still runs can write to its cache. Such a copy is of no single moment.
	after, err := source.Stat()
	if err != nil {
		return reject(SourceUnreadable, name, "%v", err)
	}
	if count != file.size || after.Size() != file.size || !after.ModTime().Equal(info.ModTime()) {
		return reject(SourceUnreadable, name, "it changed while it was read")
	}
	p.hash.Sum(p.entries[len(p.entries)-1].digest[:0])
	p.expanded += file.size
	return nil
}

// header records the entry and starts it in the archive. PAX adds a record only for what the plain header cannot
// hold: a long or non-ASCII name, a very large file, or a fraction of a second.
func (p *packer) header(entry entry, modified time.Time) error {
	if err := interrupted(p.ctx); err != nil {
		return err
	}
	header := tar.Header{
		Format: tar.FormatPAX, Name: entry.path, Mode: int64(entry.mode), Size: entry.size, Linkname: entry.target,
		ModTime: modified,
	}
	switch entry.kind {
	case directoryKind:
		header.Typeflag, header.Name = tar.TypeDir, entry.path+"/"
	case fileKind:
		header.Typeflag = tar.TypeReg
	case linkKind:
		header.Typeflag = tar.TypeSymlink
	}
	if err := p.archive.WriteHeader(&header); err != nil {
		return reject(StorageUnwritable, entry.path, "%v", err)
	}
	p.entries = append(p.entries, entry)
	return nil
}

func permissions(info fs.FileInfo) uint32 { return uint32(info.Mode().Perm()) & permitted }

// interruptible fails the read that follows an interruption.
type interruptible struct {
	ctx    context.Context
	source io.Reader
}

func (i interruptible) Read(buffer []byte) (int, error) {
	if err := interrupted(i.ctx); err != nil {
		return 0, err
	}
	return i.source.Read(buffer)
}
