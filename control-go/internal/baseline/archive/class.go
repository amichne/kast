package archive

import (
	"path"
	"regexp"
	"strings"
)

// Class is what Kast can prove about one path of a component that Gradle used. A file system does not record which
// process wrote a file, so only the name, the type and the bytes of a path decide. The zero value is Unknown.
type Class int

const (
	// Unknown is every path that no form accepts. A change never deletes, moves or replaces one.
	Unknown Class = iota
	// Housekeeping is what Gradle writes in every cache and makes again without the network.
	Housekeeping
	// Database is one file that Gradle changes in place. The copy of the new baseline replaces it.
	Database
	// Derived is an entry that Gradle computes from local inputs.
	Derived
	// Downloaded is an entry that Gradle got from the network. A change keeps what the new baseline does not supply.
	Downloaded
)

// form is one shape of a path beneath the root of a component. A part in angle brackets is a name of partForms, and a
// last part of two stars is everything below.
type form struct {
	component Component
	pattern   string
	class     Class
	// entry is how many leading parts name the unit that Gradle writes and that a change keeps or discards as a whole.
	entry int
	// writer is the action that writes the path. Each form was observed on a machine where only a restore, Gradle and
	// Kast ran.
	writer string
}

// forms is the closed table of what a change accepts, beside the rules of Pack and Extract. The first form that fits a
// path decides, and a path that fits none is Unknown.
var forms = []form{
	{Distribution, "CACHEDIR.TAG", Housekeeping, 1, "Gradle marks its caches for backup tools"},
	{Distribution, "<distribution>/<name>/<distribution>.zip.lck", Housekeeping, 3, "the wrapper locks an installation"},
	{Distribution, "<distribution>/<name>/<distribution>.zip.ok", Downloaded, 2, "the wrapper marks a complete distribution"},
	{Distribution, "<distribution>/<name>/<release>/**", Downloaded, 2, "the wrapper unpacks a distribution"},

	{Modules, "modules-2.lock", Housekeeping, 1, "Gradle locks the cache"},
	{Modules, "gc.properties", Housekeeping, 1, "Gradle records its last cleanup"},
	{Modules, "<metadata>/<name>.bin", Database, 2, "Gradle records each resolution in place"},
	{Modules, "<metadata>/descriptors/<name>/<name>/<name>/<key>/descriptor.bin", Downloaded, 7,
		"Gradle stores the metadata of a module that it read"},
	{Modules, "files-2.1/<name>/<name>/<name>/<sha1>/<name>", Downloaded, 6, "Gradle stores a file of a module"},

	{Transforms, ".internal/gc.properties", Housekeeping, 2, "Gradle records its last cleanup"},
	{Transforms, ".internal/locks/<key>.lock", Housekeeping, 3, "Gradle locks a transform"},
	{Transforms, "<key>/metadata.bin", Derived, 1, "Gradle records the origin of a transform"},
	{Transforms, "<key>/results.bin", Derived, 1, "Gradle records the outputs of a transform"},
	{Transforms, "<key>/transformed/**", Derived, 1, "Gradle transforms an artifact"},

	{GeneratedJars, "generated-gradle-jars.lock", Housekeeping, 1, "Gradle locks the cache"},
	{GeneratedJars, "<name>.jar", Derived, 1, "Gradle generates its API from its distribution"},

	{Jdks, "<name>.lock", Housekeeping, 1, "Gradle locks a download or an installation of a JDK"},
	{Jdks, "<name>.tar.gz", Downloaded, 1, "Gradle downloads a JDK"},
	{Jdks, "<name>/**", Downloaded, 1, "Gradle unpacks a JDK"},

	{BuildCache, "build-cache-1.lock", Housekeeping, 1, "Gradle locks the cache"},
	{BuildCache, "gc.properties", Housekeeping, 1, "Gradle records its last cleanup"},
	{BuildCache, "<key>", Derived, 1, "Gradle saves the outputs of a task"},
}

const everythingBelow = "**"

// partForms are the names that a pattern uses for one part of a path.
var partForms = strings.NewReplacer(
	"<distribution>", `gradle-[^/]+-(?:bin|all)`,
	"<release>", `gradle-[^/]+`,
	"<metadata>", `metadata-[0-9.]+`,
	"<key>", `[0-9a-f]{32}`,
	// Gradle leaves out the leading zeros of a SHA-1.
	"<sha1>", `[0-9a-f]{1,40}`,
	"<name>", `[^/]+`,
)

// shape is a form whose parts are compiled.
type shape struct {
	form
	parts []*regexp.Regexp
	// open means that the form accepts everything below its parts.
	open bool
}

var shapes = compile(forms)

func compile(forms []form) []shape {
	var compiled []shape
	for _, form := range forms {
		below, open := strings.CutSuffix(form.pattern, "/"+everythingBelow)
		next := shape{form: form, open: open}
		for part := range strings.SplitSeq(below, "/") {
			next.parts = append(next.parts, regexp.MustCompile(`^(?:`+partForms.Replace(quoteDots(part))+`)$`))
		}
		compiled = append(compiled, next)
	}
	return compiled
}

func quoteDots(part string) string { return strings.ReplaceAll(part, ".", `\.`) }

// verdict is the class of one path and the entry that it belongs to, both relative to the root of the component.
type verdict struct {
	class Class
	entry string
	// reason says why the class is Unknown, or is empty.
	reason string
	// open means that the path lies in a tree that Gradle unpacks or computes, which can hold links.
	open bool
	// hashed means that the path names the SHA-1 of the bytes. Only equal bytes prove the class.
	hashed bool
}

const unrecognized = "no action of Gradle or Kast that is known here writes it"

// moduleFiles is the one directory whose paths name the SHA-1 of their bytes.
const moduleFiles = "files-2.1/"

// classify is total: a path that no form accepts is Unknown. The name is relative to the root of the component.
func (s Selection) classify(name string) verdict {
	parts := strings.Split(name, "/")
	for _, shape := range shapes {
		if shape.component != s.component || !shape.fits(parts) {
			continue
		}
		entry := strings.Join(parts[:shape.entry], "/")
		if reason := s.private(path.Join(s.root, name), false); reason != "" {
			return verdict{class: Unknown, entry: entry, reason: reason}
		}
		return verdict{class: shape.class, entry: entry, open: shape.open,
			hashed: shape.component == Modules && strings.HasPrefix(name, moduleFiles)}
	}
	return verdict{class: Unknown, reason: unrecognized}
}

func (s shape) fits(parts []string) bool {
	if s.open && len(parts) <= len(s.parts) || !s.open && len(parts) != len(s.parts) {
		return false
	}
	for index, part := range s.parts {
		if !part.MatchString(parts[index]) {
			return false
		}
	}
	return true
}
