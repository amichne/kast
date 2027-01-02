package archive

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"math/rand/v2"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"testing/iotest"
	"time"
)

const (
	version    = "9.9.4"
	modules    = "caches/modules-2"
	transforms = "caches/9.9.4/transforms"
	buildCache = "caches/build-cache-1"
	// buildCacheKey is the name of one entry of the build cache.
	buildCacheKey = "0123456789abcdef0123456789abcdef"
)

var stamp = time.Date(2026, 12, 31, 4, 30, 47, 123456789, time.UTC)

func selected(t *testing.T, component Component) Selection {
	t.Helper()
	selection, err := Select(component, version)
	if err != nil {
		t.Fatal(err)
	}
	return selection
}

// plant writes one file with an exact mode and time, whatever the umask is.
func plant(t *testing.T, home, name, content string, mode os.FileMode, modified time.Time) {
	t.Helper()
	file := filepath.Join(home, filepath.FromSlash(name))
	if err := os.MkdirAll(filepath.Dir(file), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(file, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := errors.Join(os.Chmod(file, mode), os.Chtimes(file, modified, modified)); err != nil {
		t.Fatal(err)
	}
}

// gradleHome holds every component, and beside them the paths that no component may carry.
func gradleHome(t *testing.T) string {
	t.Helper()
	home := t.TempDir()
	long := strings.Repeat("long-directory-name/", 12)
	plant(t, home, modules+"/files-2.1/org.a/a/1/c0/a-1.jar", "jar bytes", 0o644, stamp)
	plant(t, home, modules+"/files-2.1/org.a/a/1/c1/a-1.pom", "", 0o600, stamp.Truncate(time.Second))
	plant(t, home, modules+"/files-2.1/org.a/a/1/c2/ide.zip", "a dependency", 0o444, stamp)
	plant(t, home, modules+"/files-2.1/"+long+"ü.jar", strings.Repeat("0123456789", 100_000), 0o755, stamp)
	plant(t, home, modules+"/modules-2.lock", "lock", 0o644, stamp)
	plant(t, home, modules+"/gc.properties", "", 0o644, stamp)
	plant(t, home, "wrapper/dists/gradle-9.9.4-bin/h/gradle/bin/gradle", "#!/bin/sh", 0o755, stamp)
	plant(t, home, "wrapper/dists/gradle-9.9.4-bin/h/gradle-bin.zip.ok", "", 0o644, stamp)
	for _, name := range []string{"gradle-bin.zip", "gradle-bin.zip.lck", "gradle-bin.zip.part"} {
		plant(t, home, "wrapper/dists/gradle-9.9.4-bin/h/"+name, "transient", 0o644, stamp)
	}
	plant(t, home, "caches/9.9.4/transforms/k/transformed/a.jar", "transformed", 0o644, stamp)
	plant(t, home, "caches/9.9.4/generated-gradle-jars/gradle-api-9.9.4.jar", "generated", 0o644, stamp)
	plant(t, home, "caches/9.9.4/generated-gradle-jars/generated-gradle-jars.lock", "lock", 0o644, stamp)
	for _, name := range []string{"temurin-21/.ready", "temurin-21/legal/java.base/LICENSE", "older-17/jdk-17.0.9+9/provisioned.ok",
		"partial-11/bin/java", "download.tar.gz", "temurin-21.reserved.lock"} {
		plant(t, home, "jdks/"+name, "", 0o644, stamp)
	}
	plant(t, home, "jdks/temurin-21/bin/java", "launcher", 0o755, stamp)
	for _, name := range []string{buildCacheKey, "build-cache-1.lock", "gc.properties", buildCacheKey + ".failed", "build-1.tmp"} {
		plant(t, home, buildCache+"/"+name, "outputs", 0o644, stamp)
	}
	plant(t, home, "gradle.properties", "token=secret", 0o600, stamp)
	plant(t, home, "init.d/evil.gradle", "secret", 0o600, stamp)
	for link, target := range map[string]string{
		modules + "/files-2.1/current":        "org.a/a/1",
		modules + "/files-2.1/org.a/a/latest": "../../current/c0/a-1.jar",
		"jdks/temurin-21/legal/LICENSE":       "java.base/LICENSE",
	} {
		if err := os.Symlink(target, filepath.Join(home, link)); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.Chmod(filepath.Join(home, modules, "files-2.1/org.a"), 0o750); err != nil {
		t.Fatal(err)
	}
	return home
}

func packed(t *testing.T, home string, selection Selection) ([]byte, Summary) {
	t.Helper()
	var buffer bytes.Buffer
	summary, err := Pack(t.Context(), &buffer, home, selection)
	if err != nil {
		t.Fatal(err)
	}
	return buffer.Bytes(), summary
}

func (s Summary) limits() Limits { return Limits{ExpandedBytes: s.ExpandedBytes, Entries: s.Entries} }

// tree describes everything beneath directory: type, mode, content or link target, and each file's time.
func tree(t *testing.T, directory string) []string {
	t.Helper()
	var lines []string
	err := filepath.WalkDir(directory, func(name string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		relative, _ := filepath.Rel(directory, name)
		line := fmt.Sprintf("%s %v", relative, info.Mode())
		switch {
		case info.Mode().IsRegular():
			raw, err := os.ReadFile(name)
			if err != nil {
				return err
			}
			line += fmt.Sprintf(" %q %d", raw, info.ModTime().UnixNano())
		case info.Mode()&fs.ModeSymlink != 0:
			target, err := os.Readlink(name)
			if err != nil {
				return err
			}
			line = relative + " -> " + target
		}
		lines = append(lines, line)
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	return lines
}

// settle gives each file beneath directory the time of its content.
func settle(t *testing.T, directory string) {
	t.Helper()
	err := filepath.WalkDir(directory, func(name string, entry fs.DirEntry, err error) error {
		if err != nil || !entry.Type().IsRegular() {
			return err
		}
		raw, err := os.ReadFile(name)
		if err != nil {
			return err
		}
		modified := timeOf(sha256.Sum256(raw))
		return os.Chtimes(name, modified, modified)
	})
	if err != nil {
		t.Fatal(err)
	}
}

func rejected(t *testing.T, err error, want Failure) *Rejection {
	t.Helper()
	var rejection *Rejection
	if !errors.As(err, &rejection) {
		t.Fatalf("error %v, want %s", err, want)
	}
	if rejection.Failure != want {
		t.Fatalf("%v, want %s", err, want)
	}
	return rejection
}

func TestARoundTripKeepsTheComponentAndNothingElse(t *testing.T) {
	home := gradleHome(t)
	omitted := map[Component][]string{
		Distribution:  {"gradle-9.9.4-bin/h/gradle-bin.zip ", "gradle-9.9.4-bin/h/gradle-bin.zip.lck ", "gradle-9.9.4-bin/h/gradle-bin.zip.part "},
		Modules:       {"modules-2.lock ", "gc.properties "},
		GeneratedJars: {"generated-gradle-jars.lock "},
		Jdks:          {"partial-11", "download.tar.gz ", "temurin-21.reserved.lock "},
		BuildCache:    {"build-cache-1.lock ", "gc.properties ", buildCacheKey + ".failed ", "build-1.tmp "},
	}
	for _, component := range []Component{Distribution, Modules, Transforms, GeneratedJars, Jdks, BuildCache} {
		selection := selected(t, component)
		raw, summary := packed(t, home, selection)
		staging := t.TempDir()
		extracted, err := Extract(t.Context(), bytes.NewReader(raw), staging, selection, summary.limits())
		if err != nil {
			t.Fatal(err)
		}
		if extracted != summary || len(summary.Content) != 64 {
			t.Errorf("%s: extracted %+v, packed %+v", selection.Root(), extracted, summary)
		}
		if selection.TimedByContent() {
			settle(t, filepath.Join(home, selection.Root()))
		}
		want := slices.DeleteFunc(tree(t, filepath.Join(home, selection.Root())), func(line string) bool {
			return slices.ContainsFunc(omitted[component], func(name string) bool { return strings.HasPrefix(line, name) })
		})
		if got := tree(t, filepath.Join(staging, selection.Root())); !slices.Equal(got, want) {
			t.Errorf("%s: extracted\n%s\nwant\n%s", selection.Root(), strings.Join(got, "\n"), strings.Join(want, "\n"))
		}
		if int64(len(want)) != summary.Entries {
			t.Errorf("%s: %d entries, want %d", selection.Root(), summary.Entries, len(want))
		}
		// Only the parents of the component stand beside it, and they are private.
		for parent := filepath.Dir(selection.Root()); parent != "."; parent = filepath.Dir(parent) {
			listed, err := os.ReadDir(filepath.Join(staging, parent))
			info, statErr := os.Stat(filepath.Join(staging, parent))
			if err != nil || statErr != nil || len(listed) != 1 || info.Mode().Perm() != 0o700 {
				t.Errorf("%s: %v, %v, %v, %v", parent, listed, info, err, statErr)
			}
		}
	}
}

func TestTheSameTreeGivesTheSameBytes(t *testing.T) {
	first, summary := packed(t, gradleHome(t), selected(t, Modules))
	home := gradleHome(t)
	second, again := packed(t, home, selected(t, Modules))
	if !bytes.Equal(first, second) || summary != again {
		t.Error("two equal trees gave different archives")
	}
	jar := filepath.Join(home, modules, "files-2.1/org.a/a/1/c0/a-1.jar")
	if err := os.Chtimes(jar, stamp, stamp.Add(time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if touched, moved := packed(t, home, selected(t, Modules)); !bytes.Equal(first, touched) || moved != summary {
		t.Error("another download of the same files gave another layer")
	}
	transform := filepath.Join(home, transforms, "k/transformed/a.jar")
	before, same := packed(t, home, selected(t, Transforms))
	if err := os.Chtimes(transform, stamp, stamp.Add(time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if after, moved := packed(t, home, selected(t, Transforms)); bytes.Equal(before, after) || moved != same {
		t.Error("the time of a transform must change the archive and not the content")
	}
	if err := os.Chmod(jar, 0o755); err != nil {
		t.Fatal(err)
	}
	if _, changed := packed(t, home, selected(t, Modules)); changed.Content == summary.Content {
		t.Error("a mode must change the content")
	}
}

// The IDE compares size and time. A later baseline can put other bytes of equal size at the same path, so they need
// another time. The test of WorkspaceLibraryStamps has the same time for the same bytes.
func TestALibraryHasTheTimeOfItsContent(t *testing.T) {
	times := map[string]time.Time{}
	for _, content := range []string{"abc", "abd"} {
		home, staging := t.TempDir(), t.TempDir()
		name := modules + "/files-2.1/org.a/a/1/c0/a-1.jar"
		plant(t, home, name, content, 0o644, stamp)
		raw, summary := packed(t, home, selected(t, Modules))
		if _, err := Extract(t.Context(), bytes.NewReader(raw), staging, selected(t, Modules), summary.limits()); err != nil {
			t.Fatal(err)
		}
		info, err := os.Stat(filepath.Join(staging, name))
		if err != nil {
			t.Fatal(err)
		}
		times[content] = info.ModTime()
		if kept, err := os.Stat(filepath.Join(home, name)); err != nil || !kept.ModTime().Equal(stamp) {
			t.Errorf("the producer's file changed: %v, %v", kept, err)
		}
	}
	if want := time.Unix(946_684_800+195_527_019, 0); !times["abc"].Equal(want) || times["abd"].Equal(want) {
		t.Errorf("times %v, want %v only for abc", times, want.UTC())
	}
}

// The IDE compares milliseconds, so a time in whole seconds would mark every library as changed.
func TestAFileKeepsItsTimeToTheNanosecond(t *testing.T) {
	for _, modified := range []time.Time{
		time.Date(2026, 12, 31, 14, 15, 44, 123456789, time.UTC),
		time.Date(2026, 12, 31, 14, 15, 44, 0, time.UTC),
		time.Date(1969, 12, 31, 14, 15, 44, 123456789, time.UTC),
	} {
		home, staging := t.TempDir(), t.TempDir()
		plant(t, home, transforms+"/a.jar", "x", 0o644, modified)
		raw, summary := packed(t, home, selected(t, Transforms))
		if _, err := Extract(t.Context(), bytes.NewReader(raw), staging, selected(t, Transforms), summary.limits()); err != nil {
			t.Fatal(err)
		}
		info, err := os.Stat(filepath.Join(staging, transforms, "a.jar"))
		if err != nil {
			t.Fatal(err)
		}
		if !info.ModTime().Equal(modified) {
			t.Errorf("restored %v, want %v", info.ModTime().UTC(), modified)
		}
	}
}

// A program that follows the comment of contentDigest computed this value. Published manifests hold such digests.
func TestTheContentDigestKeepsItsEncoding(t *testing.T) {
	entries := []entry{
		{path: "r/b", kind: linkKind, mode: 0o755, target: "a"},
		{path: "r/a", kind: fileKind, mode: 0o644, size: 3, digest: sha256.Sum256([]byte("abc"))},
		{path: "r", kind: directoryKind, mode: 0o755},
	}
	const want = "f6c51d187d4ce5654059e7f64b1a91a6b8cd67935d0faa22ab9d9c7f4a4bac13"
	if got := contentDigest(entries); got != want {
		t.Errorf("content %s, want %s", got, want)
	}
}

func TestPackDropsThePermissionsThatNoArchiveCarries(t *testing.T) {
	home := t.TempDir()
	plant(t, home, transforms+"/tool", "x", 0o777|os.ModeSetuid|os.ModeSetgid|os.ModeSticky, stamp)
	raw, summary := packed(t, home, selected(t, Transforms))
	staging := t.TempDir()
	if _, err := Extract(t.Context(), bytes.NewReader(raw), staging, selected(t, Transforms), summary.limits()); err != nil {
		t.Fatal(err)
	}
	if info, err := os.Stat(filepath.Join(staging, transforms, "tool")); err != nil || info.Mode() != 0o755 {
		t.Errorf("mode %v, %v", info.Mode(), err)
	}
}

func TestPackRefusesByName(t *testing.T) {
	link := func(target string) func(string) error {
		return func(name string) error { return os.Symlink(target, name) }
	}
	fifo := func(name string) error { return syscall.Mkfifo(name, 0o600) }
	cases := map[string]struct {
		at    string
		make  func(string) error
		want  Failure
		named string
	}{
		"FIFO":                  {transforms + "/pipe", fifo, ForbiddenType, transforms + "/pipe"},
		"FIFO as a lock":        {transforms + "/pipe.lock", fifo, ForbiddenType, transforms + "/pipe.lock"},
		"absolute link":         {transforms + "/link", link("/etc/passwd"), EscapingLink, transforms + "/link"},
		"link to the home":      {transforms + "/link", link("../../gradle.properties"), EscapingLink, transforms + "/link"},
		"link that detours":     {transforms + "/link", link("a/../b"), EscapingLink, transforms + "/link"},
		"line feed":             {transforms + "/a\nb", func(name string) error { return os.WriteFile(name, nil, 0o600) }, UnsafePath, transforms + "/a\nb"},
		"backslash":             {transforms + `/a\b`, func(name string) error { return os.Mkdir(name, 0o700) }, UnsafePath, transforms + `/a\b`},
		"root that is a link":   {transforms, link("other"), ForbiddenType, transforms},
		"root that is absent":   {"caches/transforms-1", func(string) error { return nil }, ComponentAbsent, transforms},
		"parent that is a link": {"caches", link("elsewhere"), ForbiddenType, "caches"},
	}
	for name, test := range cases {
		t.Run(name, func(t *testing.T) {
			home := t.TempDir()
			place := filepath.Join(home, test.at)
			if err := errors.Join(os.MkdirAll(filepath.Dir(place), 0o700), test.make(place)); err != nil {
				t.Fatal(err)
			}
			_, err := Pack(t.Context(), io.Discard, home, selected(t, Transforms))
			if got := rejected(t, err, test.want); got.Path != test.named {
				t.Errorf("names %q, want %q", got.Path, test.named)
			}
		})
	}
	_, err := Pack(t.Context(), io.Discard, filepath.Join(t.TempDir(), "none"), selected(t, Transforms))
	rejected(t, err, ComponentAbsent)
	_, err = Pack(t.Context(), brokenWriter{}, gradleHome(t), selected(t, Transforms))
	rejected(t, err, StorageUnwritable)
}

type brokenWriter struct{}

func (brokenWriter) Write([]byte) (int, error) { return 0, syscall.ENOSPC }

func TestSelectAcceptsOneSafeVersionPart(t *testing.T) {
	if selection, err := Select(GeneratedJars, version); err != nil || selection.Root() != "caches/9.9.4/generated-gradle-jars" {
		t.Errorf("%q, %v", selection.Root(), err)
	}
	for _, good := range []string{"9.9.4", "9.10-rc-1", "9.10-20261231000000+0000"} {
		if selection, err := Select(Transforms, good); err != nil || selection.Root() != "caches/"+good+"/transforms" {
			t.Errorf("%q: %q, %v", good, selection.Root(), err)
		}
	}
	for _, bad := range []string{"", ".", "..", "../..", "a/b", "/9", `9\9`, "9\n", "9\x00", strings.Repeat("9", 256)} {
		for _, component := range []Component{Distribution, Modules, Transforms, GeneratedJars, Jdks, BuildCache} {
			_, err := Select(component, bad)
			rejected(t, err, SelectionInvalid)
		}
	}
	for _, unknown := range []Component{0, BuildCache + 1} {
		_, err := Select(unknown, version)
		rejected(t, err, SelectionInvalid)
	}
	_, err := Pack(t.Context(), io.Discard, t.TempDir(), Selection{})
	rejected(t, err, SelectionInvalid)
	_, err = Extract(t.Context(), strings.NewReader(""), t.TempDir(), Selection{}, Limits{})
	rejected(t, err, SelectionInvalid)
}

// member is one crafted entry. Its zero mode means a plausible one.
type member struct {
	header tar.Header
	body   string
}

func directory(name string) member {
	return member{header: tar.Header{Typeflag: tar.TypeDir, Name: name + "/", Mode: 0o755}}
}

func file(name, body string) member {
	return member{header: tar.Header{Typeflag: tar.TypeReg, Name: name, Mode: 0o644, Size: int64(len(body))}, body: body}
}

func symlink(name, target string) member {
	return member{header: tar.Header{Typeflag: tar.TypeSymlink, Name: name, Mode: 0o755, Linkname: target}}
}

func special(kind byte, name string) member {
	return member{header: tar.Header{Typeflag: kind, Name: name, Mode: 0o644, Linkname: transforms + "/a"}}
}

func moded(entry member, mode int64) member {
	entry.header.Mode = mode
	return entry
}

func recorded(entry member, key, value string) member {
	entry.header.PAXRecords = map[string]string{key: value}
	entry.header.Format = tar.FormatPAX
	return entry
}

func framed(t *testing.T, members ...member) []byte {
	t.Helper()
	var buffer bytes.Buffer
	writer := tar.NewWriter(&buffer)
	for _, entry := range members {
		if err := writer.WriteHeader(&entry.header); err != nil {
			t.Fatal(err)
		}
		if _, err := io.WriteString(writer, entry.body); err != nil {
			t.Fatal(err)
		}
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	return buffer.Bytes()
}

func compressed(t *testing.T, raw []byte) []byte {
	t.Helper()
	var buffer bytes.Buffer
	writer := gzip.NewWriter(&buffer)
	if _, err := writer.Write(raw); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	return buffer.Bytes()
}

func TestExtractRefusesWhatPackNeverWrites(t *testing.T) {
	root, a := directory(transforms), transforms+"/a"
	below := func(entries ...member) []member { return append([]member{root}, entries...) }
	// The tar writer refuses the records of a sparse file, so they are written under another name of the same length.
	sparse := framed(t, root, member{header: tar.Header{Typeflag: tar.TypeReg, Name: a, Mode: 0o644, Size: 515,
		Format: tar.FormatPAX, PAXRecords: map[string]string{"XNU.sparse.major": "1", "XNU.sparse.minor": "0",
			"XNU.sparse.name": a, "XNU.sparse.realsize": "3"}}, body: "1\n0\n3\n" + strings.Repeat("\x00", 506) + "abc"})
	sparse = bytes.ReplaceAll(sparse, []byte("XNU.sparse."), []byte("GNU.sparse."))
	oldSparse := framed(t, root, file(a, ""))
	rewrite(oldSparse[512:1024], func(block []byte) {
		block[156] = tar.TypeGNUSparse
		copy(block[257:265], "ustar  \x00")
	})
	slashed := framed(t, root, file(transforms+"/a_", "abc"))
	rewrite(slashed[512:1024], func(block []byte) { block[len(transforms+"/a")] = '/' })

	plain := framed(t, root, file(a, "abc"))
	cases := map[string]struct {
		members []member
		stream  []byte
		want    Failure
	}{
		"absolute path":              {members: below(file("/etc/cron.d/a", "x")), want: UnsafePath},
		"parent part":                {members: below(file(transforms+"/../../init.d/a.gradle", "x")), want: UnsafePath},
		"leading parent":             {members: below(file("../a", "x")), want: UnsafePath},
		"current part":               {members: below(file(transforms+"/./a", "x")), want: UnsafePath},
		"empty part":                 {members: below(file(transforms+"//a", "x")), want: UnsafePath},
		"backslash":                  {members: below(file(transforms+`/..\a`, "x")), want: UnsafePath},
		"line feed":                  {members: below(file(transforms+"/a\nb", "x")), want: UnsafePath},
		"carriage return":            {members: below(file(transforms+"/a\rb", "x")), want: UnsafePath},
		"file with a trailing slash": {stream: compressed(t, slashed), want: UnsafePath},
		"long part":                  {members: below(file(transforms+"/"+strings.Repeat("a", 256), "x")), want: UnsafePath},
		"long path":                  {members: below(file(transforms+strings.Repeat("/"+strings.Repeat("a", 200), 21), "x")), want: UnsafePath},
		"deep path":                  {members: below(file(transforms+strings.Repeat("/a", 64), "x")), want: UnsafePath},

		"init script":             {members: below(directory("init.d"), file("init.d/a.gradle", "x")), want: OutsideSelection},
		"sibling with the prefix": {members: below(directory(transforms + "-evil")), want: OutsideSelection},
		"other component":         {members: below(directory("wrapper")), want: OutsideSelection},
		"lock file":               {members: below(file(transforms+"/modules-2.lock", "x")), want: OutsideSelection},

		"hard link":             {members: below(file(a, "x"), special(tar.TypeLink, transforms+"/b")), want: ForbiddenType},
		"character device":      {members: below(special(tar.TypeChar, a)), want: ForbiddenType},
		"block device":          {members: below(special(tar.TypeBlock, a)), want: ForbiddenType},
		"FIFO":                  {members: below(special(tar.TypeFifo, a)), want: ForbiddenType},
		"global header":         {members: []member{{header: tar.Header{Typeflag: tar.TypeXGlobalHeader, PAXRecords: map[string]string{"path": a}}}}, want: ForbiddenType},
		"sparse file":           {stream: compressed(t, sparse), want: ForbiddenType},
		"old GNU sparse file":   {stream: compressed(t, oldSparse), want: ForbiddenType},
		"root that is a file":   {members: []member{file(transforms, "x")}, want: ForbiddenType},
		"root that is a link":   {members: []member{symlink(transforms, "transforms-1")}, want: ForbiddenType},
		"parent that is a link": {members: []member{symlink("caches", "transforms-1")}, want: ForbiddenType},

		"setuid":                   {members: below(moded(file(a, "x"), 0o4755)), want: ForbiddenMode},
		"setgid":                   {members: below(moded(file(a, "x"), 0o2755)), want: ForbiddenMode},
		"sticky directory":         {members: below(moded(directory(a), 0o1755)), want: ForbiddenMode},
		"group-writable":           {members: below(moded(file(a, "x"), 0o664)), want: ForbiddenMode},
		"other-writable directory": {members: below(moded(directory(a), 0o757)), want: ForbiddenMode},
		"link with another mode":   {members: below(moded(symlink(a, "b"), 0o777)), want: ForbiddenMode},
		"unreadable file":          {members: below(moded(file(a, "x"), 0o200)), want: ForbiddenMode},
		"read-only directory":      {members: below(moded(directory(a), 0o555)), want: ForbiddenMode},

		"duplicate file":   {members: below(file(a, "x"), file(a, "y")), want: DuplicateEntry},
		"duplicate root":   {members: below(root), want: DuplicateEntry},
		"link over a file": {members: below(file(a, "x"), symlink(a, "b")), want: DuplicateEntry},
		"file over a link": {members: below(symlink(a, "b"), file(a, "x")), want: DuplicateEntry},

		"entry beneath a file":      {members: below(file(a, "x"), file(a+"/b", "y")), want: BeneathNonDirectory},
		"entry beneath a link":      {members: below(symlink(a, "b"), file(a+"/b", "y")), want: BeneathNonDirectory},
		"entry deep beneath a link": {members: below(symlink(a, "b"), file(a+"/b/c/d", "y")), want: BeneathNonDirectory},

		"absolute link":           {members: below(symlink(a, "/etc/passwd")), want: EscapingLink},
		"link that leaves":        {members: below(symlink(a, "../9.9.4")), want: EscapingLink},
		"link that leaves deeply": {members: below(directory(a), symlink(a+"/b", "../../../../gradle.properties")), want: EscapingLink},
		"link without a target":   {members: below(symlink(a, "")), want: EscapingLink},
		"link with a line feed":   {members: below(symlink(a, "b\nc")), want: EscapingLink},
		// Its text stays inside, but its resolution passes through the first link and leaves.
		"link that leaves through a link": {members: below(directory(a), directory(a+"/b"), symlink(a+"/b/c", "../.."),
			symlink(transforms+"/d", "a/b/c/../../x")), want: EscapingLink},

		"extended attribute":        {members: below(recorded(file(a, "x"), "SCHILY.xattr.security.capability", "x")), want: MalformedArchive},
		"file before its directory": {members: below(file(transforms+"/b/a", "x")), want: MalformedArchive},
		"no root":                   {members: nil, want: MalformedArchive},
		"fewer entries":             {members: below(), want: MalformedArchive},
		"not gzip":                  {stream: plain, want: MalformedArchive},
		"empty stream":              {stream: []byte{}, want: MalformedArchive},
		"not tar":                   {stream: compressed(t, bytes.Repeat([]byte("x"), 1024)), want: MalformedArchive},
		"truncated gzip":            {stream: compressed(t, plain)[:60], want: MalformedArchive},
		"truncated checksum":        {stream: chopped(compressed(t, plain), 4), want: MalformedArchive},
		"wrong checksum":            {stream: append(chopped(compressed(t, plain), 8), make([]byte, 8)...), want: MalformedArchive},
		"truncated file":            {stream: compressed(t, plain[:1024+2]), want: MalformedArchive},
		"no tar trailer":            {stream: compressed(t, chopped(plain, 1024)), want: MalformedArchive},
		"half a tar trailer":        {stream: compressed(t, chopped(plain, 512)), want: MalformedArchive},
		"data after the trailer":    {stream: compressed(t, append(slices.Clone(plain), 0)), want: MalformedArchive},
		"second archive":            {stream: compressed(t, append(slices.Clone(plain), plain...)), want: MalformedArchive},
		"second gzip member":        {stream: append(compressed(t, plain), compressed(t, nil)...), want: MalformedArchive},
		"data after gzip":           {stream: append(compressed(t, plain), 0), want: MalformedArchive},
	}
	for name, test := range cases {
		t.Run(name, func(t *testing.T) {
			stream := test.stream
			if stream == nil {
				stream = compressed(t, framed(t, test.members...))
			}
			outer := t.TempDir()
			staging := filepath.Join(outer, "home", "staging")
			if err := os.MkdirAll(staging, 0o700); err != nil {
				t.Fatal(err)
			}
			limits := Limits{ExpandedBytes: 3, Entries: 2}
			if len(test.members) > 2 {
				limits.Entries = int64(len(test.members))
			}
			summary, err := Extract(t.Context(), bytes.NewReader(stream), staging, selected(t, Transforms), limits)
			rejected(t, err, test.want)
			if summary != (Summary{}) {
				t.Errorf("a refusal reported %+v", summary)
			}
			for _, line := range tree(t, outer) {
				name, _, _ := strings.Cut(line, " ")
				inside := strings.HasPrefix(name, "home/staging/"+transforms+"/")
				if !inside && !slices.Contains([]string{".", "home", "home/staging", "home/staging/caches", "home/staging/caches/9.9.4", "home/staging/" + transforms}, name) {
					t.Errorf("a refusal wrote %s", line)
				}
				if strings.Contains(line, " -> ") {
					t.Errorf("a refusal created the link %s", line)
				}
			}
		})
	}
	// The members that every case varies are themselves admitted.
	accepted := []member{directory("caches"), root, file(a, "abc"), directory(transforms + "/b"), symlink(transforms+"/b/c", "../a")}
	if _, err := Extract(t.Context(), bytes.NewReader(compressed(t, framed(t, accepted...))), t.TempDir(), selected(t, Transforms),
		Limits{ExpandedBytes: 3, Entries: 5}); err != nil {
		t.Error(err)
	}
}

func chopped(raw []byte, count int) []byte { return slices.Clone(raw[:len(raw)-count]) }

// rewrite edits a tar header block in a way that the tar writer refuses, and corrects its checksum.
func rewrite(block []byte, edit func([]byte)) {
	edit(block)
	copy(block[148:156], "        ")
	sum := 0
	for _, value := range block {
		sum += int(value)
	}
	copy(block[148:156], fmt.Sprintf("%06o\x00 ", sum))
}

func TestExtractStopsAtTheDeclaredTotals(t *testing.T) {
	root := directory(transforms)
	extract := func(limits Limits, members ...member) (string, error) {
		staging := t.TempDir()
		_, err := Extract(t.Context(), bytes.NewReader(compressed(t, framed(t, members...))), staging, selected(t, Transforms), limits)
		return filepath.Join(staging, transforms), err
	}
	a, b := file(transforms+"/a", "abc"), file(transforms+"/b", "defg")
	if _, err := extract(Limits{ExpandedBytes: 7, Entries: 3}, root, a, b); err != nil {
		t.Fatal(err)
	}
	written, err := extract(Limits{ExpandedBytes: 6, Entries: 3}, root, a, b)
	if got := rejected(t, err, TooManyBytes); got.Path != transforms+"/b" {
		t.Errorf("names %q", got.Path)
	}
	if lines := tree(t, written); len(lines) != 2 {
		t.Errorf("wrote %v past the limit", lines)
	}
	_, err = extract(Limits{ExpandedBytes: 7, Entries: 2}, root, a, b)
	rejected(t, err, TooManyEntries)
	_, err = extract(Limits{ExpandedBytes: 8, Entries: 3}, root, a, b)
	rejected(t, err, MalformedArchive)
	_, err = extract(Limits{ExpandedBytes: 7, Entries: 4}, root, a, b)
	rejected(t, err, MalformedArchive)
	_, err = extract(Limits{ExpandedBytes: -1, Entries: -1}, root)
	rejected(t, err, TooManyEntries)
}

// endless repeats one chunk, compressed on the fly, and counts how much of the stream a reader took.
func endless(t *testing.T, prefix, chunk []byte) (io.Reader, *atomic.Int64) {
	t.Helper()
	reader, writer := io.Pipe()
	var expanded atomic.Int64
	var wait sync.WaitGroup
	wait.Go(func() {
		archive := gzip.NewWriter(writer)
		_, err := archive.Write(prefix)
		for err == nil {
			_, err = archive.Write(chunk)
			expanded.Add(int64(len(chunk)))
		}
	})
	t.Cleanup(func() {
		reader.Close()
		wait.Wait()
	})
	return reader, &expanded
}

func TestABombStopsAtTheLimit(t *testing.T) {
	const declared = 1 << 20
	// The header promises more than the manifest, so nothing of the file is written.
	huge := member{header: tar.Header{Typeflag: tar.TypeReg, Name: transforms + "/a", Mode: 0o644, Size: 1 << 40}}
	var prefix bytes.Buffer
	writer := tar.NewWriter(&prefix)
	root := directory(transforms)
	if err := errors.Join(writer.WriteHeader(&root.header), writer.WriteHeader(&huge.header)); err != nil {
		t.Fatal(err)
	}
	staging := t.TempDir()
	stream, _ := endless(t, prefix.Bytes(), make([]byte, 1<<20))
	_, err := Extract(t.Context(), stream, staging, selected(t, Transforms), Limits{ExpandedBytes: declared, Entries: 2})
	rejected(t, err, TooManyBytes)
	if lines := tree(t, filepath.Join(staging, transforms)); len(lines) != 1 {
		t.Errorf("wrote %v", lines)
	}

	// The tar reader consumes extended records without end before it reports an entry.
	records := recorded(file(transforms+"/a", ""), "comment", strings.Repeat("a", 1<<16))
	repeated := chopped(framed(t, records), tarTrailer+512)
	stream, expanded := endless(t, framed(t, root)[:512], repeated)
	_, err = Extract(t.Context(), stream, t.TempDir(), selected(t, Transforms), Limits{ExpandedBytes: declared, Entries: 2})
	rejected(t, err, TooManyBytes)
	// The compressor holds some megabytes of so repetitive a stream before the reader sees them.
	if expanded.Load() > 256<<20 {
		t.Errorf("read %d bytes for a limit of %d", expanded.Load(), declared)
	}
}

func TestComponentsShareOneStagingDirectory(t *testing.T) {
	home := gradleHome(t)
	type part struct {
		selection Selection
		raw       []byte
		summary   Summary
	}
	var parts []part
	for _, component := range []Component{Distribution, Modules, Transforms, GeneratedJars, Jdks, BuildCache} {
		selection := selected(t, component)
		raw, summary := packed(t, home, selection)
		parts = append(parts, part{selection, raw, summary})
	}
	for range 20 {
		staging := t.TempDir()
		var wait sync.WaitGroup
		for _, part := range parts {
			wait.Go(func() {
				got, err := Extract(t.Context(), bytes.NewReader(part.raw), staging, part.selection, part.summary.limits())
				if err != nil || got != part.summary {
					t.Errorf("%s: %+v, %v", part.selection.Root(), got, err)
				}
			})
		}
		wait.Wait()
	}
}

func TestExtractNeverEntersWhatStagingHolds(t *testing.T) {
	raw, summary := packed(t, gradleHome(t), selected(t, Modules))
	outside := t.TempDir()
	cases := map[string]struct {
		at   string
		make func(string) error
		want Failure
	}{
		"existing root":         {modules, func(name string) error { return os.Mkdir(name, 0o700) }, TargetOccupied},
		"root linked outside":   {modules, func(name string) error { return os.Symlink(outside, name) }, TargetOccupied},
		"parent linked outside": {"caches", func(name string) error { return os.Symlink(outside, name) }, TargetOccupied},
		"parent that is a file": {"caches", func(name string) error { return os.WriteFile(name, nil, 0o600) }, TargetOccupied},
	}
	for name, test := range cases {
		t.Run(name, func(t *testing.T) {
			staging := t.TempDir()
			place := filepath.Join(staging, test.at)
			if err := errors.Join(os.MkdirAll(filepath.Dir(place), 0o700), test.make(place)); err != nil {
				t.Fatal(err)
			}
			_, err := Extract(t.Context(), bytes.NewReader(raw), staging, selected(t, Modules), summary.limits())
			rejected(t, err, test.want)
			if lines := tree(t, outside); len(lines) != 1 {
				t.Errorf("wrote outside: %v", lines)
			}
		})
	}
	_, err := Extract(t.Context(), bytes.NewReader(raw), filepath.Join(outside, "none"), selected(t, Modules), summary.limits())
	rejected(t, err, StorageUnwritable)
}

func TestABrokenSourceIsNotAMalformedArchive(t *testing.T) {
	raw, summary := packed(t, gradleHome(t), selected(t, Modules))
	for _, length := range []int{0, 5, len(raw) / 2, len(raw)} {
		source := io.MultiReader(bytes.NewReader(raw[:length]), iotest.ErrReader(syscall.ECONNRESET))
		_, err := Extract(t.Context(), source, t.TempDir(), selected(t, Modules), summary.limits())
		rejected(t, err, SourceUnreadable)
	}
}

// cancelling calls cancel after some reads or writes, in the middle of a large file.
type cancelling struct {
	stream io.ReadWriter
	left   int
	cancel func()
}

func (c *cancelling) step() {
	if c.left--; c.left == 0 {
		c.cancel()
	}
}

func (c *cancelling) Read(buffer []byte) (int, error) {
	c.step()
	return c.stream.Read(buffer[:min(len(buffer), 64<<10)])
}

func (c *cancelling) Write(buffer []byte) (int, error) {
	c.step()
	return c.stream.Write(buffer)
}

func TestAnInterruptionStopsALargeFile(t *testing.T) {
	home := t.TempDir()
	noise := make([]byte, 8<<20)
	rand.NewChaCha8([32]byte{}).Read(noise)
	plant(t, home, transforms+"/large.jar", string(noise), 0o644, stamp)
	raw, summary := packed(t, home, selected(t, Transforms))

	ctx, cancel := context.WithCancel(t.Context())
	var written bytes.Buffer
	_, err := Pack(ctx, &cancelling{&written, 3, cancel}, home, selected(t, Transforms))
	rejected(t, err, Interrupted)
	if written.Len() > len(raw)/2 {
		t.Errorf("packed %d of %d bytes after the interruption", written.Len(), len(raw))
	}

	ctx, cancel = context.WithCancel(t.Context())
	source := bytes.NewBuffer(raw)
	_, err = Extract(ctx, &cancelling{source, 3, cancel}, t.TempDir(), selected(t, Transforms), summary.limits())
	rejected(t, err, Interrupted)
	if source.Len() < len(raw)/2 {
		t.Errorf("read all but %d of %d bytes after the interruption", source.Len(), len(raw))
	}
}

func TestPackRefusesAFileThatChangesMeanwhile(t *testing.T) {
	home := t.TempDir()
	noise := make([]byte, 8<<20)
	rand.NewChaCha8([32]byte{}).Read(noise)
	jar := filepath.Join(home, transforms, "large.jar")
	for name, change := range map[string]func(){
		"grown":     func() { _ = os.Truncate(jar, 9<<20) },
		"shortened": func() { _ = os.Truncate(jar, 1<<20) },
	} {
		plant(t, home, transforms+"/large.jar", string(noise), 0o644, stamp)
		_, err := Pack(t.Context(), &cancelling{&bytes.Buffer{}, 3, change}, home, selected(t, Transforms))
		if got := rejected(t, err, SourceUnreadable); got.Path != transforms+"/large.jar" {
			t.Errorf("%s: names %q", name, got.Path)
		}
	}
}

// A cache and a distribution can hold files that a person or a company added. None of them is part of a baseline.
func TestOnlyTheKnownPartsOfAComponentTravel(t *testing.T) {
	home := gradleHome(t)
	want, _ := packed(t, home, selected(t, Modules))
	plant(t, home, modules+"/unknown/settings.xml", "secret", 0o600, stamp)
	plant(t, home, modules+"/notes.txt", "secret", 0o600, stamp)
	if got, _ := packed(t, home, selected(t, Modules)); !bytes.Equal(got, want) {
		t.Error("an unknown part of the module cache was packed")
	}
	want, _ = packed(t, home, selected(t, Distribution))
	plant(t, home, "wrapper/dists/gradle-8.14-bin/h/gradle/bin/gradle", "other", 0o755, stamp)
	plant(t, home, "wrapper/dists/CACHEDIR.TAG", "tag", 0o644, stamp)
	if got, _ := packed(t, home, selected(t, Distribution)); !bytes.Equal(got, want) {
		t.Error("the distribution of another build was packed")
	}
	inside := "wrapper/dists/gradle-9.9.4-bin/h/gradle/"
	plant(t, home, inside+"init.d/readme.txt", "documentation", 0o644, stamp)
	packed(t, home, selected(t, Distribution))
	for _, name := range []string{inside + "init.d/corp.gradle", inside + "gradle.properties"} {
		plant(t, home, name, "secret", 0o600, stamp)
		_, err := Pack(t.Context(), io.Discard, home, selected(t, Distribution))
		if got := rejected(t, err, OutsideSelection); got.Path != name {
			t.Errorf("names %q, want %q", got.Path, name)
		}
		if err := os.Remove(filepath.Join(home, name)); err != nil {
			t.Fatal(err)
		}
	}
	// A link gives the scripts another name.
	plant(t, home, inside+"conf/corp.gradle", "secret", 0o600, stamp)
	scripts := filepath.Join(home, inside+"init.d")
	if err := errors.Join(os.RemoveAll(scripts), os.Symlink("conf", scripts)); err != nil {
		t.Fatal(err)
	}
	_, err := Pack(t.Context(), io.Discard, home, selected(t, Distribution))
	rejected(t, err, OutsideSelection)
}

func TestExtractRefusesTheUnknownPartsOfAComponent(t *testing.T) {
	dists := "wrapper/dists"
	release := []member{directory(dists), directory(dists + "/gradle-9.9.4-bin"), directory(dists + "/gradle-9.9.4-bin/init.d")}
	for name, test := range map[string]struct {
		component Component
		members   []member
	}{
		"module collection state": {Modules, []member{directory(modules), file(modules+"/gc.properties", "")}},
		"module lock":             {Modules, []member{directory(modules), file(modules+"/modules-2.lock", "x")}},
		"unknown module part":     {Modules, []member{directory(modules), directory(modules + "/unknown")}},
		"other release":           {Distribution, []member{directory(dists), directory(dists + "/gradle-8.14-bin")}},
		"init script":             {Distribution, append(release, file(dists+"/gradle-9.9.4-bin/init.d/a.gradle", "x"))},
		"properties":              {Distribution, append(release, file(dists+"/gradle-9.9.4-bin/gradle.properties", "x"))},
		"link": {Distribution, []member{directory(dists), directory(dists + "/gradle-9.9.4-bin"),
			symlink(dists+"/gradle-9.9.4-bin/init.d", "conf")}},
		"partial JDK":       {Jdks, []member{directory("jdks"), directory("jdks/a"), file("jdks/a/java", "x")}},
		"misplaced marker":  {Jdks, []member{directory("jdks"), directory("jdks/a"), file("jdks/a/provisioned.ok", "")}},
		"marker of a JDK":   {Jdks, []member{directory("jdks"), directory("jdks/a"), directory("jdks/a/.ready")}},
		"download of a JDK": {Jdks, []member{directory("jdks"), file("jdks/a.tar.gz", "x")}},
		"unfinished output": {BuildCache, []member{directory(buildCache), file(buildCache+"/"+buildCacheKey+".failed", "x")}},
		"file below an output": {BuildCache, []member{directory(buildCache), directory(buildCache + "/" + buildCacheKey),
			file(buildCache+"/"+buildCacheKey+"/a", "x")}},
		"link beside a JDK": {Jdks, []member{directory("jdks"), symlink("jdks/a", "b")}},
	} {
		t.Run(name, func(t *testing.T) {
			_, err := Extract(t.Context(), bytes.NewReader(compressed(t, framed(t, test.members...))), t.TempDir(),
				selected(t, test.component), Limits{ExpandedBytes: 3, Entries: 9})
			rejected(t, err, OutsideSelection)
		})
	}
}

// Without the owner's bits, nobody could move or delete a restored tree.
func TestPackMakesEachEntryUsableByItsOwner(t *testing.T) {
	home := t.TempDir()
	plant(t, home, transforms+"/k/a.jar", "x", 0o044, stamp)
	if err := os.Chmod(filepath.Join(home, transforms, "k"), 0o555); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(filepath.Join(home, transforms, "k"), 0o700) })
	if os.Geteuid() != 0 {
		t.Skip("only root can read the unreadable file")
	}
	raw, summary := packed(t, home, selected(t, Transforms))
	staging := t.TempDir()
	if _, err := Extract(t.Context(), bytes.NewReader(raw), staging, selected(t, Transforms), summary.limits()); err != nil {
		t.Fatal(err)
	}
	for name, want := range map[string]fs.FileMode{"k": 0o755, "k/a.jar": 0o444} {
		if info, err := os.Stat(filepath.Join(staging, transforms, name)); err != nil || info.Mode().Perm() != want {
			t.Errorf("%s has the mode %v, want %v", name, info.Mode().Perm(), want)
		}
	}
}
