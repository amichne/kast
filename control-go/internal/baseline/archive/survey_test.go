package archive

import (
	"bytes"
	"context"
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

// moduleFile is the path that Gradle gives to a download: the SHA-1 of its bytes, without the leading zeros.
func moduleFile(module, content string) string {
	digest := sha1.Sum([]byte(content))
	return modules + "/files-2.1/" + module + "/" + strings.TrimLeft(hex.EncodeToString(digest[:]), "0") + "/a.jar"
}

// zeroes is a text whose SHA-1 starts with a zero.
func zeroes(t *testing.T) string {
	t.Helper()
	for number := range 1000 {
		text := strings.Repeat("z", number)
		if digest := sha1.Sum([]byte(text)); digest[0]>>4 == 0 {
			return text
		}
	}
	t.Fatal("no short text has such a SHA-1")
	return ""
}

func inspect(t *testing.T, home string, component Component) Survey {
	t.Helper()
	survey, err := Inspect(t.Context(), home, selected(t, component))
	if err != nil {
		t.Fatal(err)
	}
	return survey
}

// Each row is a path that the restore, Gradle or Kast wrote on a machine that ran nothing else, or the nearest path
// that none of them wrote.
func TestEveryPathHasOneClass(t *testing.T) {
	const key = buildCacheKey
	for _, row := range []struct {
		component Component
		name      string
		want      Class
	}{
		{Distribution, "CACHEDIR.TAG", Housekeeping},
		{Distribution, "gradle-9.9.4-bin/h4sh/gradle-9.9.4-bin.zip.lck", Housekeeping},
		{Distribution, "gradle-9.9.4-bin/h4sh/gradle-9.9.4-bin.zip.ok", Downloaded},
		{Distribution, "gradle-9.9.3-bin/h4sh/gradle-9.9.3/lib/gradle-core.jar", Downloaded},
		{Distribution, "gradle-9.9.3-bin/h4sh/gradle-9.9.3/init.d/readme.txt", Downloaded},
		{Distribution, "gradle-9.9.3-bin/h4sh/gradle-9.9.3/init.d/mirror.gradle", Unknown},
		{Distribution, "gradle-9.9.3-bin/h4sh/gradle-9.9.3/gradle.properties", Unknown},
		{Distribution, "gradle-9.9.3-bin/h4sh/gradle-9.9.3-bin.zip.part", Unknown},
		{Distribution, "internal-gradle/h4sh/bin/gradle", Unknown},

		{Modules, "modules-2.lock", Housekeeping},
		{Modules, "gc.properties", Housekeeping},
		{Modules, "metadata-2.107/module-metadata.bin", Database},
		{Modules, "metadata-2.107/descriptors/org.a/a/1/" + key + "/descriptor.bin", Downloaded},
		{Modules, "metadata-2.107/descriptors/org.a/a/1/descriptor.bin", Unknown},
		{Modules, "files-2.1/org.a/a/1/c0/a-1.jar", Downloaded},
		{Modules, "files-2.1/org.a/a/1/a-1.jar", Unknown},
		{Modules, "files-2.1/org.a/a/1/notahash/a-1.jar", Unknown},
		{Modules, "backup.zip", Unknown},

		{Transforms, ".internal/gc.properties", Housekeeping},
		{Transforms, ".internal/locks/" + key + ".lock", Housekeeping},
		{Transforms, key + "/metadata.bin", Derived},
		{Transforms, key + "/results.bin", Derived},
		{Transforms, key + "/transformed/classes/a/A.class", Derived},
		{Transforms, key + "/notes.txt", Unknown},
		{Transforms, "mine/transformed/a.jar", Unknown},

		{GeneratedJars, "generated-gradle-jars.lock", Housekeeping},
		{GeneratedJars, "gradle-api-9.9.4.jar", Derived},
		{GeneratedJars, "gradle-api-9.9.4.jar.bak", Unknown},

		{Jdks, "temurin-21.reserved.lock", Housekeeping},
		{Jdks, "jdk21-any-vendor-21.tar.gz", Downloaded},
		{Jdks, "temurin-21/.ready", Downloaded},
		{Jdks, "temurin-21/lib/security/cacerts", Downloaded},
		{Jdks, "notes.txt", Unknown},

		{BuildCache, "build-cache-1.lock", Housekeeping},
		{BuildCache, "gc.properties", Housekeeping},
		{BuildCache, key, Derived},
		{BuildCache, key + ".failed", Unknown},
		{BuildCache, key + "/a", Unknown},
	} {
		found := selected(t, row.component).classify(row.name)
		if found.class != row.want || (found.class == Unknown) != (found.reason != "") {
			t.Errorf("%s beneath %s is %d because of %q, want %d", row.name, selected(t, row.component).Root(),
				found.class, found.reason, row.want)
		}
	}
}

func TestAModuleFileIsADownloadOnlyWhenItsBytesProveIt(t *testing.T) {
	home := t.TempDir()
	plant(t, home, moduleFile("org.a/a/1", "jar bytes"), "jar bytes", 0o644, stamp)
	short := zeroes(t)
	plant(t, home, moduleFile("org.a/short/1", short), short, 0o644, stamp)
	edited := moduleFile("org.a/edited/1", "released")
	plant(t, home, edited, "released, then edited", 0o644, stamp)
	survey := inspect(t, home, Modules)
	if survey.Kept != (Tally{2, int64(len("jar bytes") + len(short))}) || survey.Strangers.Total != 1 ||
		survey.Strangers.Named[0].Path != edited || !strings.Contains(survey.Strangers.Named[0].Reason, "SHA-1") {
		t.Errorf("the survey is %+v", survey)
	}
}

// A file system can hold a name that is right and a type that Gradle never makes there.
func TestALinkOrASpecialFileCanBeAStranger(t *testing.T) {
	home := t.TempDir()
	plant(t, home, "jdks/a-21/.ready", "", 0o644, stamp)
	for name, target := range map[string]string{
		"jdks/a-21/legal/LICENSE":    "../.ready",
		"jdks/a-21/lib/cacerts":      "/etc/ssl/certs/cacerts",
		"jdks/linked.lock":           "a-21/.ready",
		"caches/build-cache-1/spare": "elsewhere",
	} {
		file := filepath.Join(home, name)
		if err := errors.Join(os.MkdirAll(filepath.Dir(file), 0o755), os.Symlink(target, file)); err != nil {
			t.Fatal(err)
		}
	}
	if err := syscall.Mkfifo(filepath.Join(home, "jdks/a-21/pipe"), 0o644); err != nil {
		t.Fatal(err)
	}
	strangers := inspect(t, home, Jdks).Strangers
	var found []string
	for _, stranger := range strangers.Named {
		found = append(found, stranger.Path)
	}
	if want := []string{"jdks/a-21/lib/cacerts", "jdks/a-21/pipe", "jdks/linked.lock"}; !slices.Equal(found, want) {
		t.Errorf("the strangers are %+v, want %v", strangers, want)
	}
	if err := os.Symlink(filepath.Join(home, "jdks"), filepath.Join(home, "caches/modules-2")); err != nil {
		t.Fatal(err)
	}
	if strangers := inspect(t, home, Modules).Strangers; strangers.Total != 1 || strangers.Named[0].Path != modules {
		t.Errorf("a linked component has %+v", strangers)
	}
}

func TestAnUnpackedTreeNeedsItsMarkerAndKeepsIt(t *testing.T) {
	home := t.TempDir()
	plant(t, home, "jdks/whole-21/bin/java", "java", 0o755, stamp)
	plant(t, home, "jdks/whole-21/.ready", "", 0o644, stamp)
	plant(t, home, "jdks/partial-21/bin/java", "java", 0o755, stamp)
	plant(t, home, "jdks/edited-21/.ready", "", 0o644, stamp)
	plant(t, home, "jdks/edited-21/lib/security/cacerts", "a company's certificate", 0o644, stamp.Add(time.Hour))
	strangers := inspect(t, home, Jdks).Strangers
	if strangers.Total != 2 || strangers.Named[0].Path != "jdks/edited-21/lib/security/cacerts" ||
		strangers.Named[1].Path != "jdks/partial-21" {
		t.Errorf("the strangers are %+v", strangers)
	}
}

// The layer gives each file the time of its content, and a survey finds an edit by its time.
func TestARestoredDistributionIsNotTakenForAnEditedOne(t *testing.T) {
	home, selection := t.TempDir(), selected(t, Distribution)
	entry := "wrapper/dists/gradle-9.9.4-bin/h4sh/"
	for number := range 20 {
		plant(t, home, fmt.Sprintf("%sgradle-9.9.4/lib/%d.jar", entry, number), strconv.Itoa(number), 0o644, stamp)
	}
	plant(t, home, entry+"gradle-9.9.4-bin.zip.ok", "", 0o644, stamp)
	raw, summary := packed(t, home, selection)
	restored := t.TempDir()
	if _, err := Extract(t.Context(), bytes.NewReader(raw), restored, selection, summary.limits()); err != nil {
		t.Fatal(err)
	}
	if found := inspect(t, restored, Distribution).Strangers; found.Total != 0 {
		t.Errorf("%d files of a restored distribution are strangers: %v", found.Total, found.Named)
	}
	plant(t, restored, entry+"gradle-9.9.4/lib/0.jar", "edited", 0o644, time.Now())
	if found := inspect(t, restored, Distribution).Strangers; found.Total != 1 {
		t.Errorf("%d strangers after one edit, want 1: %v", found.Total, found.Named)
	}
}

func TestTheNamedStrangersAreBoundedAndAllAreCounted(t *testing.T) {
	home := t.TempDir()
	for number := range 25 {
		plant(t, home, buildCache+"/mine/"+string(rune('a'+number)), "x", 0o644, stamp)
	}
	if strangers := inspect(t, home, BuildCache).Strangers; strangers.Total != 25 || len(strangers.Named) != maximumNamed {
		t.Errorf("there are %d strangers, and %d are named", strangers.Total, len(strangers.Named))
	}
}

// The release file tells whether two JDKs of one name are the same.
func TestAnEditThatKeptItsTimeIsFoundInTheSameRelease(t *testing.T) {
	old, next := t.TempDir(), t.TempDir()
	for _, home := range []string{old, next} {
		plant(t, home, "jdks/a-21/release", "21.0.1", 0o644, stamp)
		plant(t, home, "jdks/a-21/bin/java", "java", 0o755, stamp)
		plant(t, home, "jdks/a-21/.ready", "", 0o644, stamp)
	}
	plant(t, old, "jdks/a-21/bin/java", "mine", 0o755, stamp)
	plant(t, old, "jdks/a-21/lib/mine.jar", "mine", 0o644, stamp)
	changed, err := inspect(t, old, Jdks).Changed(t.Context(), next)
	if err != nil || changed.Total != 2 || changed.Named[0].Path != "jdks/a-21/bin/java" {
		t.Errorf("the changed files are %+v, %v", changed, err)
	}
	plant(t, next, "jdks/a-21/release", "21.0.2", 0o644, stamp)
	if changed, err := inspect(t, old, Jdks).Changed(t.Context(), next); err != nil || changed.Total != 0 {
		t.Errorf("another release has %+v, %v", changed, err)
	}
}

// Gradle finds a kept module again only with its descriptor, and a database only beside its own descriptors.
func TestCarryGivesWhatTheNewComponentLacks(t *testing.T) {
	old, next := t.TempDir(), t.TempDir()
	const descriptor = "/descriptors/org.b/b/1/" + buildCacheKey + "/descriptor.bin"
	kept, shared := moduleFile("org.b/b/1", "only here"), moduleFile("org.a/a/1", "in both")
	plant(t, old, kept, "only here", 0o644, stamp)
	plant(t, old, shared, "in both", 0o644, stamp)
	plant(t, old, modules+"/metadata-2.107/module-metadata.bin", "old", 0o644, stamp)
	plant(t, old, modules+"/metadata-2.107"+descriptor, "b", 0o644, stamp)
	plant(t, old, modules+"/metadata-2.99/module-metadata.bin", "older Gradle", 0o644, stamp)
	plant(t, old, modules+"/metadata-2.99"+descriptor, "b", 0o644, stamp)
	plant(t, old, modules+"/gc.properties", "", 0o644, stamp)
	plant(t, next, shared, "in both", 0o600, stamp)
	plant(t, next, modules+"/metadata-2.107/module-metadata.bin", "new", 0o644, stamp)
	survey := inspect(t, old, Modules)
	// The second run is the one after an interruption.
	for range 2 {
		if err := survey.Carry(t.Context(), next); err != nil {
			t.Fatal(err)
		}
	}
	want := map[string]string{
		kept: "only here", shared: "in both",
		modules + "/metadata-2.107/module-metadata.bin": "new",
		modules + "/metadata-2.107" + descriptor:        "b",
		modules + "/metadata-2.99/module-metadata.bin":  "older Gradle",
		modules + "/metadata-2.99" + descriptor:         "b",
	}
	found := map[string]string{}
	err := filepath.WalkDir(next, func(name string, entry os.DirEntry, err error) error {
		if err != nil || entry.IsDir() {
			return err
		}
		content, err := os.ReadFile(name)
		below, _ := filepath.Rel(next, name)
		found[filepath.ToSlash(below)] = string(content)
		return err
	})
	if err != nil || len(found) != len(want) {
		t.Errorf("the new component holds %v, %v", found, err)
	}
	for name, content := range want {
		if found[name] != content {
			t.Errorf("%s holds %q, want %q", name, found[name], content)
		}
	}
}

func TestAnInterruptedSurveyIsNoSurvey(t *testing.T) {
	home := t.TempDir()
	plant(t, home, moduleFile("org.a/a/1", "x"), "x", 0o644, stamp)
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	var rejection *Rejection
	if _, err := Inspect(ctx, home, selected(t, Modules)); !errors.As(err, &rejection) || rejection.Failure != Interrupted {
		t.Errorf("the survey ended with %v", err)
	}
}
