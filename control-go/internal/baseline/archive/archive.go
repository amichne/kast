// Package archive packs one component of a Gradle home into a tar+gzip stream, and extracts it into a staging directory.
//
// Gradle runs what a restored home holds. Extract therefore accepts only what Pack writes: directories, regular files
// and contained links beneath the one root of the component. Both directions apply the same rules from this file.
package archive

import (
	"cmp"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"hash"
	"io"
	"path"
	"regexp"
	"slices"
	"strings"
)

// Component is the closed set of the parts of a Gradle home that a baseline can carry.
type Component int

// The zero value is no component, so that a forgotten one cannot select anything.
const (
	Distribution Component = iota + 1
	Modules
	Transforms
	GeneratedJars
	Jdks
	BuildCache
)

// Selection is one component at one Gradle version. Only Select makes a usable one.
type Selection struct {
	component Component
	root      string
	version   string
}

// Select admits a component and the Gradle version whose files it holds. The version becomes part of a path.
func Select(component Component, gradleVersion string) (Selection, error) {
	if !safePath(gradleVersion) || strings.Contains(gradleVersion, "/") {
		return Selection{}, reject(SelectionInvalid, "", "the Gradle version %.64q is not one path part", gradleVersion)
	}
	switch component {
	case Distribution:
		return Selection{component, "wrapper/dists", gradleVersion}, nil
	case Modules:
		return Selection{component, "caches/modules-2", gradleVersion}, nil
	case Transforms:
		return Selection{component, "caches/" + gradleVersion + "/transforms", gradleVersion}, nil
	case GeneratedJars:
		return Selection{component, "caches/" + gradleVersion + "/generated-gradle-jars", gradleVersion}, nil
	case Jdks:
		return Selection{component, "jdks", gradleVersion}, nil
	case BuildCache:
		return Selection{component, "caches/build-cache-1", gradleVersion}, nil
	default:
		return Selection{}, reject(SelectionInvalid, "", "component %d does not exist", component)
	}
}

// TimedByContent tells whether the archive gives each file the time of its content. An import of the same build fills
// these caches with the same files, so each publication then has the same layer. A transform has random names, and the
// files of a JDK have their fixed time already.
func (s Selection) TimedByContent() bool {
	switch s.component {
	case Distribution, Modules, GeneratedJars:
		return true
	case Transforms, Jdks, BuildCache:
	}
	return false
}

// Root is the slash path of the component, relative to the Gradle home.
func (s Selection) Root() string { return s.root }

// parents are the directories above the root, from the top.
func (s Selection) parents() []string {
	var parents []string
	for index, character := range s.root {
		if character == '/' {
			parents = append(parents, s.root[:index])
		}
	}
	return parents
}

func (s Selection) contains(name string) bool {
	return name == s.root || strings.HasPrefix(name, s.root+"/")
}

// relative is a contained name as the component's own directory knows it.
func (s Selection) relative(name string) string {
	if name == s.root {
		return "."
	}
	return strings.TrimPrefix(name, s.root+"/")
}

// Limits are the declared totals of a component. Extract requires exactly these.
type Limits struct{ ExpandedBytes, Entries int64 }

// Summary measures one component. ExpandedBytes counts file content, and Entries counts files, directories and links.
// Content is the hexadecimal SHA-256 that contentDigest defines.
type Summary struct {
	ExpandedBytes, Entries int64
	Content                string
}

const (
	// maximumPath, maximumPart and maximumParts bound a path. No supported file system stores a longer part.
	maximumPath  = 4096
	maximumPart  = 255
	maximumParts = 64
	// permitted are the only mode bits in an archive.
	permitted = 0o755
	// usable are the bits that an owner needs to read a file, and to enter, change and move a directory. Without them a
	// restored tree could be neither moved nor deleted.
	usableFile      = 0o400
	usableDirectory = 0o700
	// linkMode is the one mode of a link. Systems disagree about it, and none of them uses it.
	linkMode = 0o755
	// copyBytes is the unit of a copy, and thus of an interruption.
	copyBytes = 256 << 10
)

// omissions are the regular files that Pack leaves out and Extract refuses. A component of zero means all of them.
var omissions = []struct {
	component Component
	suffix    string
	reason    string
}{
	{0, ".lock", "it is a lock of the producing machine; Gradle makes its own"},
	{Modules, "/gc.properties", "it records when the producing machine last cleaned its cache"},
	{Distribution, ".lck", "it is the wrapper's lock of the producing machine"},
	{Distribution, ".part", "it is an unfinished download"},
	{Distribution, ".zip", "the unpacked distribution replaces it; the wrapper reads only the .ok marker"},
}

// distributionName is the directory of one released Gradle distribution. The wrapper derives it from the download's name.
var distributionName = regexp.MustCompile(`^gradle-(.+)-(?:bin|all)$`)

// cacheKey is the name of one entry of the build cache: the digest of the inputs of its task. Beside the entries, Gradle
// keeps a lock, the time of its last cleanup, and files that it did not finish.
var cacheKey = regexp.MustCompile(`^[0-9a-f]{32}$`)

// foreign gives the reason why a name directly beneath the root is not part of the component, or nothing. A cache also
// holds what later Gradle releases, other builds and people put there.
func (s Selection) foreign(name string) string {
	first, _, _ := strings.Cut(s.relative(name), "/")
	switch s.component {
	case Modules:
		if first != "files-2.1" && !strings.HasPrefix(first, "metadata-") {
			return "it is neither a module file nor its metadata"
		}
	case Distribution:
		if match := distributionName.FindStringSubmatch(first); match == nil || match[1] != s.version {
			return "it is not the Gradle distribution of the wrapper"
		}
	case BuildCache:
		if !cacheKey.MatchString(s.relative(name)) {
			return "it is not an entry of the build cache"
		}
	case Transforms, GeneratedJars, Jdks:
	}
	return ""
}

// Gradle marks a JDK that it unpacked. Since 8.9 it writes jdkMarker beside the content of the download. Before, it wrote
// olderJdkMarker into the one directory of the download. An older release can write its marker before the
// JDK is complete, but it then uses that JDK itself. Gradle ignores a JDK without a marker, and beside the JDKs it keeps
// downloads and locks.
const jdkMarker, olderJdkMarker = ".ready", "provisioned.ok"

// marksJdk gives the JDK that a file of this name marks, or nothing.
func (s Selection) marksJdk(name string) string {
	directory, file := path.Split(name)
	directory = path.Clean(directory)
	switch {
	case file == jdkMarker && s.isJdk(directory):
		return directory
	case file == olderJdkMarker && s.isJdk(path.Dir(directory)):
		return path.Dir(directory)
	default:
		return ""
	}
}

// isJdk tells whether the name is the place of one JDK, directly beneath the root of the component.
func (s Selection) isJdk(name string) bool {
	return s.component == Jdks && path.Dir(name) == s.root
}

// private gives the reason why a file of an unpacked distribution must stay on its machine, or nothing. A released
// distribution has none of them, and an added one can hold a credential. It has no link either, and a link could give
// such a file another name.
func (s Selection) private(name string, link bool) string {
	if s.component != Distribution {
		return ""
	}
	if link {
		return "a released distribution has no link"
	}
	directory, base := path.Split(name)
	if base == "gradle.properties" || (path.Base(directory) == "init.d" && base != "readme.txt") {
		return "it configures Gradle on this machine, and a baseline never carries that"
	}
	return ""
}

// omitted gives the reason to leave out the regular file, or nothing.
func (s Selection) omitted(name string) string {
	for _, omission := range omissions {
		if (omission.component == 0 || omission.component == s.component) && strings.HasSuffix(name, omission.suffix) {
			return omission.reason
		}
	}
	return ""
}

// safePath is a relative slash path with no empty, current or parent part.
func safePath(name string) bool {
	if name == "" || len(name) > maximumPath || strings.ContainsAny(name, "\\\x00\r\n") {
		return false
	}
	parts := strings.Split(name, "/")
	return len(parts) <= maximumParts && !slices.ContainsFunc(parts, func(part string) bool {
		return part == "" || part == "." || part == ".." || len(part) > maximumPart
	})
}

// admitLink requires a relative target that stays in the selection.
//
// The target must be in its shortest form. Its parent parts then come first and climb real directories, because no
// entry lies beneath a link. A later parent part could instead climb from wherever another link leads.
func (s Selection) admitLink(name, target string) error {
	if target == "" || len(target) > maximumPath || strings.ContainsAny(target, "\\\x00\r\n") ||
		path.IsAbs(target) || path.Clean(target) != target || !s.contains(path.Join(path.Dir(name), target)) {
		return reject(EscapingLink, name, "its target %.512q is not a plain relative path inside %s", target, s.root)
	}
	return nil
}

type kind byte

const (
	directoryKind kind = 'd'
	fileKind      kind = 'f'
	linkKind      kind = 'l'
)

// entry is one admitted member. Size and digest are zero unless it is a file, and so is target unless it is a link.
type entry struct {
	path   string
	kind   kind
	mode   uint32
	size   int64
	digest [sha256.Size]byte
	target string
}

// contentDigest identifies what a component holds, whatever its modification times and compression are.
//
// The entries are in the byte order of their paths. Each one is its kind as one byte, then the path, the mode, the
// size, the target and the file digest. A number is 8 bytes, big-endian. A text has its length as such a number first.
func contentDigest(entries []entry) string {
	slices.SortFunc(entries, func(a, b entry) int { return cmp.Compare(a.path, b.path) })
	hash := sha256.New()
	var record []byte
	for index := range entries {
		entry := &entries[index]
		record = append(record[:0], byte(entry.kind))
		record = binary.BigEndian.AppendUint64(record, uint64(len(entry.path)))
		record = append(record, entry.path...)
		record = binary.BigEndian.AppendUint64(record, uint64(entry.mode))
		record = binary.BigEndian.AppendUint64(record, uint64(entry.size))
		record = binary.BigEndian.AppendUint64(record, uint64(len(entry.target)))
		record = append(record, entry.target...)
		record = append(record, entry.digest[:]...)
		hash.Write(record)
	}
	return hex.EncodeToString(hash.Sum(nil))
}

// summarize reorders the entries.
func summarize(entries []entry, expanded int64) Summary {
	return Summary{ExpandedBytes: expanded, Entries: int64(len(entries)), Content: contentDigest(entries)}
}

// transfer copies the source to its end and hashes it. It keeps the two sides apart, because only one is at fault.
func transfer(destination io.Writer, source io.Reader, hash hash.Hash, buffer []byte) (count int64, readErr, writeErr error) {
	for {
		n, err := source.Read(buffer)
		if n > 0 {
			hash.Write(buffer[:n])
			if _, writeErr := destination.Write(buffer[:n]); writeErr != nil {
				return count, nil, writeErr
			}
			count += int64(n)
		}
		if err == io.EOF {
			return count, nil, nil
		}
		if err != nil {
			return count, err, nil
		}
	}
}
