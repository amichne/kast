package archive

import (
	"context"
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"hash"
	"io"
	"io/fs"
	"maps"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"time"
)

// maximumNamed bounds the paths that a survey names. It counts all of them.
const maximumNamed = 10

// Stranger is a path that Kast cannot prove to be Gradle's or its own. The path is relative to the Gradle home.
type Stranger struct{ Path, Reason string }

// Strangers are the first of them in name order, and how many there are.
type Strangers struct {
	Named []Stranger
	Total int64
}

func (s *Strangers) add(name, reason string) {
	s.Total++
	if len(s.Named) < maximumNamed {
		s.Named = append(s.Named, Stranger{name, reason})
	}
}

// Add joins the strangers of another component, within the same bound.
func (s *Strangers) Add(other Strangers) {
	s.Total += other.Total
	s.Named = append(s.Named, other.Named[:min(len(other.Named), maximumNamed-len(s.Named))]...)
}

// Tally counts the entries of one fate, and the bytes of their files.
type Tally struct{ Entries, Bytes int64 }

// Add joins the counts of another component.
func (t *Tally) Add(other Tally) {
	t.Entries += other.Entries
	t.Bytes += other.Bytes
}

// Survey is what a used component holds, as a change must treat it.
type Survey struct {
	// Kept are the Downloaded entries, and Discarded are all the others that a form accepts. A new baseline can supply
	// some of the first, and it replaces or omits the second.
	Kept, Discarded Tally
	Strangers       Strangers
	home            string
	selection       Selection
	// downloaded are the names of the kept entries in order, relative to the root.
	downloaded []string
}

// Inspect gives every path of the component beneath home its class. It reads module files, because only their bytes
// prove that they are the downloads that their paths name. An absent component holds nothing.
func Inspect(ctx context.Context, home string, s Selection) (Survey, error) {
	survey := Survey{home: home, selection: s}
	component, err := openComponent(home, s)
	var rejection *Rejection
	if errors.As(err, &rejection) && rejection.Failure == ComponentAbsent {
		return survey, nil
	}
	if errors.As(err, &rejection) && rejection.Failure == ForbiddenType {
		survey.Strangers.add(rejection.Path, rejection.Detail)
		return survey, nil
	}
	if err != nil {
		return survey, err
	}
	defer component.Close()
	w := surveyor{ctx: ctx, survey: &survey, component: component, entries: map[string]bool{}, refused: map[string]bool{},
		unpacked: map[string]*unpacked{}, hash: sha1.New(), buffer: make([]byte, copyBytes)}
	if err := fs.WalkDir(component.FS(), ".", w.visit); err != nil {
		var rejection *Rejection
		if errors.As(err, &rejection) {
			return survey, err
		}
		return survey, reject(SourceUnreadable, s.root, "%v", err)
	}
	w.finish()
	return survey, nil
}

type surveyor struct {
	ctx       context.Context
	survey    *Survey
	component *os.Root
	// entries are those that were counted.
	entries map[string]bool
	// refused are the entries that hold a stranger.
	refused map[string]bool
	// unpacked are the distributions and JDKs by their entry.
	unpacked map[string]*unpacked
	hash     hash.Hash
	buffer   []byte
}

// unpacked is one distribution or JDK. Gradle writes the marker after every other file.
type unpacked struct {
	marked time.Time
	files  []dated
}

type dated struct {
	name     string
	modified time.Time
}

// stranger names a path, and the entry that holds it is no download.
func (w *surveyor) stranger(name, reason string) {
	w.refused[w.survey.selection.classify(name).entry] = true
	w.survey.Strangers.add(path.Join(w.survey.selection.root, name), reason)
}

// visit decides about each path that is not a directory. A directory has no content of its own, so what it holds
// decides about it. A build that still runs can delete a path in the meantime.
func (w *surveyor) visit(name string, entry fs.DirEntry, err error) error {
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err = errors.Join(interrupted(w.ctx), err); err != nil || entry.IsDir() {
		return err
	}
	s := w.survey.selection
	full := path.Join(s.root, name)
	found := s.classify(name)
	switch {
	case !safePath(full):
		w.stranger(name, "its name is not a plain relative path")
	case found.class == Unknown:
		w.stranger(name, found.reason)
	case entry.Type() == fs.ModeSymlink:
		return w.link(name, found)
	case !entry.Type().IsRegular():
		w.stranger(name, "it is neither a file, a directory nor a link")
	default:
		return w.file(name, found, entry)
	}
	return nil
}

// link accepts a link only in a tree that Gradle unpacks or computes, and only when it stays in the component.
func (w *surveyor) link(name string, found verdict) error {
	s := w.survey.selection
	full := path.Join(s.root, name)
	target, err := w.component.Readlink(name)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	switch {
	case !found.open:
		w.stranger(name, "it is a link")
	case s.private(full, true) != "":
		w.stranger(name, s.private(full, true))
	case s.admitLink(full, target) != nil:
		w.stranger(name, "it is a link that leaves "+s.root)
	default:
		w.count(found, 0)
	}
	return nil
}

func (w *surveyor) file(name string, found verdict, entry fs.DirEntry) error {
	info, err := entry.Info()
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	if found.hashed {
		whole, err := w.matches(name)
		if errors.Is(err, fs.ErrNotExist) {
			return nil
		}
		if err != nil {
			return err
		}
		if !whole {
			w.stranger(name, "its bytes do not have the SHA-1 that its path names")
			return nil
		}
	}
	if found.class == Downloaded && w.survey.selection.unpacks() && name != found.entry {
		w.unpack(name, found.entry, info.ModTime())
	}
	w.count(found, info.Size())
	return nil
}

func (w *surveyor) unpack(name, entry string, modified time.Time) {
	tree := w.unpacked[entry]
	if tree == nil {
		tree = &unpacked{}
		w.unpacked[entry] = tree
	}
	if !w.survey.selection.marks(name, entry) {
		tree.files = append(tree.files, dated{name, modified})
	} else if modified.After(tree.marked) {
		tree.marked = modified
	}
}

// matches compares a module file with the SHA-1 in its path.
func (w *surveyor) matches(name string) (bool, error) {
	source, err := w.component.Open(name)
	if err != nil {
		return false, err
	}
	defer source.Close()
	w.hash.Reset()
	if _, err := io.CopyBuffer(w.hash, interruptible{w.ctx, source}, w.buffer); err != nil {
		return false, err
	}
	found := strings.TrimLeft(hex.EncodeToString(w.hash.Sum(nil)), "0")
	return found == strings.TrimLeft(path.Base(path.Dir(name)), "0"), nil
}

// count adds an entry once, and each of its files.
func (w *surveyor) count(found verdict, bytes int64) {
	tally := &w.survey.Discarded
	if found.class == Downloaded {
		tally = &w.survey.Kept
	}
	if !w.entries[found.entry] {
		w.entries[found.entry] = true
		tally.Entries++
		if found.class == Downloaded {
			w.survey.downloaded = append(w.survey.downloaded, found.entry)
		}
	}
	tally.Bytes += bytes
}

// finish requires that Gradle completed each distribution and JDK, and that nobody changed one afterwards.
func (w *surveyor) finish() {
	slices.Sort(w.survey.downloaded)
	for _, entry := range slices.Sorted(maps.Keys(w.unpacked)) {
		tree := w.unpacked[entry]
		if tree.marked.IsZero() {
			w.stranger(entry, "Gradle did not complete it")
			w.refused[entry] = true
			continue
		}
		for _, file := range tree.files {
			if file.modified.After(tree.marked) {
				w.stranger(file.name, "it changed after Gradle completed "+entry)
			}
		}
	}
	w.survey.downloaded = slices.DeleteFunc(w.survey.downloaded, func(entry string) bool { return w.refused[entry] })
}

// unpacks tells whether the entries of the component are trees that Gradle unpacks and then marks.
func (s Selection) unpacks() bool { return s.component == Distribution || s.component == Jdks }

// marks tells whether the file is the marker of the entry.
func (s Selection) marks(name, entry string) bool {
	if s.component == Distribution {
		return name == entry+"/"+path.Dir(entry)+".zip.ok"
	}
	return s.marksJdk(path.Join(s.root, name)) == path.Join(s.root, entry)
}

// Changed names the files of an unpacked distribution or JDK that a replacement beneath home would lose. Two trees of
// one release must be the same: a released distribution never changes, and a JDK names its release in a file. A file
// that differs there is a person's, whatever its time is.
func (s Survey) Changed(ctx context.Context, home string) (Strangers, error) {
	var changed Strangers
	if !s.selection.unpacks() {
		return changed, nil
	}
	for _, entry := range s.downloaded {
		here, there := s.at(s.home, entry), s.at(home, entry)
		if info, err := os.Lstat(there); errors.Is(err, fs.ErrNotExist) || err == nil && !info.IsDir() {
			continue
		}
		if s.selection.component == Jdks {
			if one, err := equal(filepath.Join(here, "release"), filepath.Join(there, "release")); err != nil || !one {
				continue
			}
		}
		err := filepath.WalkDir(here, func(name string, found fs.DirEntry, err error) error {
			if err = errors.Join(interrupted(ctx), err); err != nil || !found.Type().IsRegular() {
				return err
			}
			below, err := filepath.Rel(here, name)
			if err != nil || s.selection.classify(path.Join(entry, filepath.ToSlash(below))).class != Downloaded {
				return err
			}
			same, err := equal(name, filepath.Join(there, below))
			if err == nil && !same {
				changed.add(path.Join(s.selection.root, entry, filepath.ToSlash(below)), "it differs from the released file")
			}
			return err
		})
		if err != nil {
			return changed, errors.Join(interrupted(ctx), reject(SourceUnreadable, entry, "%v", err))
		}
	}
	return changed, nil
}

// equal compares two files. An absent one is different from every file.
func equal(one, other string) (bool, error) {
	first, err := os.Open(one)
	if err != nil {
		return false, err
	}
	defer first.Close()
	second, err := os.Open(other)
	if errors.Is(err, fs.ErrNotExist) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	defer second.Close()
	left, right := make([]byte, copyBytes), make([]byte, copyBytes)
	for {
		count, err := io.ReadFull(first, left)
		found, end := io.ReadFull(second, right)
		if string(left[:count]) != string(right[:found]) {
			return false, nil
		}
		if err == nil && end == nil {
			continue
		}
		for _, err := range []error{err, end} {
			if err != nil && err != io.EOF && err != io.ErrUnexpectedEOF {
				return false, err
			}
		}
		return true, nil
	}
}

func (s Survey) at(home, name string) string {
	return filepath.Join(home, filepath.FromSlash(s.selection.root), filepath.FromSlash(name))
}

// Carry moves each Downloaded entry of the survey that the component beneath home lacks to that component. Each move is
// one rename, so that Carry can run again after an interruption. Both homes must be on one file system.
//
// The files of one metadata directory describe each other. A directory of a Gradle format that home lacks therefore
// moves as a whole, and a directory of a format that home has keeps its own databases.
func (s Survey) Carry(ctx context.Context, home string) error {
	var names []string
	if s.selection.component == Modules {
		for _, entry := range s.downloaded {
			if directory, _, _ := strings.Cut(entry, "/"); directory+"/" != moduleFiles && !slices.Contains(names, directory) {
				names = append(names, directory)
			}
		}
	}
	for _, name := range append(names, s.downloaded...) {
		if err := interrupted(ctx); err != nil {
			return err
		}
		if err := give(s.at(s.home, name), s.at(home, name)); err != nil {
			return reject(StorageUnwritable, path.Join(s.selection.root, name), "%v", err)
		}
	}
	return nil
}

// give moves one entry to an absent path. An entry that an earlier run moved, or that the new home has, stays.
func give(from, to string) error {
	if _, err := os.Lstat(to); err == nil || !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(to), 0o700); err != nil {
		return err
	}
	err := os.Rename(from, to)
	if errors.Is(err, fs.ErrNotExist) || errors.Is(err, syscall.ENOTEMPTY) || errors.Is(err, fs.ErrExist) {
		return nil
	}
	return err
}
