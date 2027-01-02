package baseline

import (
	"archive/zip"
	"bytes"
	"context"
	"crypto/sha1"
	"encoding/hex"
	"errors"
	"io"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/amichne/kast/frontend/internal/wire"
)

// library is the path that Gradle gives to a downloaded file with this content.
func library(name, content string) string {
	digest := sha1.Sum([]byte(content))
	return "caches/modules-2/files-2.1/org.example/" + name + "/1.0/" + hex.EncodeToString(digest[:]) + "/lib.jar"
}

const (
	oldKey, newKey, localKey = "0123456789abcdef0123456789abcdef", "123456789abcdef0123456789abcdef0", "23456789abcdef0123456789abcdef01"
	moduleDatabase           = "caches/modules-2/metadata-2.107/module-metadata.bin"
)

// common is the part that the two baselines of these tests share, so its components never move.
func common() map[string]string {
	return map[string]string{
		"wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4/bin/gradle":                                      "#!/bin/sh\n",
		"wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4-bin.zip.ok":                                      "",
		"caches/9.9.4/generated-gradle-jars/gradle-api-9.9.4.jar":                                          "api",
		"caches/build-cache-1/" + strings.Repeat("c", 32):                                                  "compiled",
		library("shared", "in both"):                                                                       "in both",
		"caches/9.9.4/transforms/" + oldKey + "/transformed/lib.jar":                                       "the same transform",
		"caches/9.9.4/transforms/" + oldKey + "/metadata.bin":                                              "the same transform",
		"caches/9.9.4/transforms/.internal/gc.properties":                                                  "",
		"caches/modules-2/metadata-2.107/descriptors/org.example/shared/1.0/" + oldKey + "/descriptor.bin": "d",
	}
}

func oldBaseline() map[string]string {
	files := common()
	files[library("lib", "old")] = "old"
	files[moduleDatabase] = "old database"
	files["jdks/temurin-21/bin/java"], files["jdks/temurin-21/.ready"] = "java", ""
	return files
}

// nextBaseline comes from a repository that needs no JDK any more.
func nextBaseline() map[string]string {
	files := common()
	files[library("lib", "new")] = "new"
	files[moduleDatabase] = "new database"
	files["caches/9.9.4/transforms/"+newKey+"/transformed/lib.jar"] = "another transform"
	files["caches/9.9.4/transforms/"+newKey+"/metadata.bin"] = "another transform"
	return files
}

// downloads are what Gradle got from the network here and no baseline supplies.
func downloads() map[string]string {
	return map[string]string{
		library("extra", "only here"): "only here",
		"caches/modules-2/metadata-2.107/descriptors/org.example/extra/1.0/" + localKey + "/descriptor.bin": "d",
		"caches/modules-2/metadata-2.99/descriptors/org.example/extra/1.0/" + localKey + "/descriptor.bin":  "d",
		"caches/modules-2/metadata-2.99/module-metadata.bin":                                                "an older Gradle",
		"wrapper/dists/gradle-9.9.3-bin/h4sh/gradle-9.9.3/bin/gradle":                                       "#!/bin/sh\n",
		"wrapper/dists/gradle-9.9.3-bin/h4sh/gradle-9.9.3-bin.zip.ok":                                       "",
	}
}

// leavings are what Gradle makes again by itself.
func leavings() map[string]string {
	return map[string]string{
		"caches/modules-2/modules-2.lock":                                "lock",
		"caches/modules-2/gc.properties":                                 "",
		"caches/9.9.4/transforms/" + localKey + "/results.bin":           "local",
		"caches/9.9.4/transforms/" + localKey + "/transformed/local.jar": "local",
	}
}

func joined(parts ...map[string]string) map[string]string {
	all := map[string]string{}
	for _, part := range parts {
		maps.Copy(all, part)
	}
	return all
}

// used is a machine that restored the old baseline and then ran Gradle and Kast.
type used struct {
	*fixture
	old, next             string
	oldLayout, nextLayout string
}

func newUsed(t *testing.T) *used {
	t.Helper()
	f := newFixture(t)
	f.product.used = true
	u := &used{fixture: f}
	u.old, u.oldLayout = f.publish(t, "old", oldBaseline())
	u.next, u.nextLayout = f.publish(t, "next", nextBaseline())
	f.product.importing = func() wire.BaselineImport {
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeInstalled,
			Donor: "the donor of " + indexName(t, f.product.imported)}
	}
	f.reference = u.old
	if err := os.MkdirAll(f.product.workspace.Root, 0o700); err != nil {
		t.Fatal(err)
	}
	f.must(t, wire.BaselineModeRequired)
	f.product.workspace.Prepared = true
	home := f.product.workspace.GradleHome
	plant(t, home, joined(downloads(), leavings(), map[string]string{moduleDatabase: "changed in place"}))
	return u
}

// indexName reads the name that publish gave to an index.
func indexName(t *testing.T, path string) string {
	t.Helper()
	archive, err := zip.OpenReader(path)
	if err != nil {
		t.Fatal(err)
	}
	defer archive.Close()
	entry, err := archive.Open("manifest.json")
	if err != nil {
		t.Fatal(err)
	}
	defer entry.Close()
	name, err := io.ReadAll(entry)
	if err != nil {
		t.Fatal(err)
	}
	return string(name)
}

func (u *used) replace(ctx context.Context, mode wire.BaselineMode, reference string) (settled, error) {
	result, _, err := u.restore(ctx, request{mode: mode, reference: reference, replace: true}, u.product.workspace)
	return result, err
}

func (u *used) mustReplace(t *testing.T, reference string) settled {
	t.Helper()
	result, err := u.replace(t.Context(), wire.BaselineModeRequired, reference)
	if err != nil {
		t.Fatalf("%v\n%s", err, u.log)
	}
	return result
}

// held is everything beneath the Gradle home of the used machine before a change.
func held() map[string]string {
	return joined(oldBaseline(), downloads(), leavings(), map[string]string{moduleDatabase: "changed in place"})
}

// changed is what the machine holds after the change. Both old and new JDK-free baselines leave the JDK in place.
func changed() map[string]string {
	files := joined(nextBaseline(), downloads())
	files[library("lib", "old")] = "old"
	files["jdks/temurin-21/bin/java"], files["jdks/temurin-21/.ready"] = "java", ""
	return files
}

func digestOf(reference string) string { return reference[strings.LastIndex(reference, "@")+1:] }

func TestAReplacementKeepsDownloadsAndDiscardsWhatGradleMakesAgain(t *testing.T) {
	u := newUsed(t)
	result := u.mustReplace(t, u.next)
	if result.plan.Decision != wire.BaselineDecisionReuse || result.receipt.Digest != digestOf(u.next) {
		t.Errorf("the replacement ended with %+v", result)
	}
	u.requireFiles(t, changed())
	u.requireSettled(t)
	if want := []string{u.product.workspace.Root}; !slices.Equal(u.product.retired, want) {
		t.Errorf("the retired workspaces are %v, want %v", u.product.retired, want)
	}
}

// The next restore of each baseline must find what the first one supplied, so no component moves twice.
func TestAChangeThereAndBackTransfersOnlyWhatDiffers(t *testing.T) {
	u := newUsed(t)
	u.mustReplace(t, u.next)
	u.product.workspace.Prepared = true
	receipt, _, err := u.store.receipt()
	if err != nil || receipt.Earlier == nil || len(*receipt.Earlier) != 1 ||
		(*receipt.Earlier)[0].Blob.Kind != wire.BaselineComponentKindGradleJdks {
		t.Errorf("the receipt forgot the JDK of the earlier restore: %+v, %v", receipt, err)
	}
	for _, candidate := range u.product.others["old"].Candidates {
		switch candidate.Blob.Kind {
		case wire.BaselineComponentKindGradleDistribution, wire.BaselineComponentKindGradleGeneratedJars,
			wire.BaselineComponentKindGradleJdks, wire.BaselineComponentKindGradleBuildCache:
			blob := filepath.Join(u.oldLayout, "blobs/sha256", strings.TrimPrefix(candidate.Blob.Digest, "sha256:"))
			if err := os.Truncate(blob, 0); err != nil {
				t.Fatal(err)
			}
		case wire.BaselineComponentKindGradleModules, wire.BaselineComponentKindGradleTransforms,
			wire.BaselineComponentKindWorkspaceIndex:
		}
	}
	u.mustReplace(t, u.old)
	want := joined(oldBaseline(), downloads())
	want[library("lib", "new")] = "new"
	u.requireFiles(t, want)
	if again, err := u.try(t.Context(), wire.BaselineModeRequired); err != nil ||
		again.plan.Observation != wire.BaselineObservationAlreadyRestored {
		t.Errorf("the first baseline is not complete again: %+v, %v", again.plan, err)
	}
}

func TestAPlainPreparationKeepsAnotherBaselineAndNamesTheCommand(t *testing.T) {
	u := newUsed(t)
	// The requested digest is in the reference, so nothing of the baseline is read.
	if err := os.RemoveAll(u.nextLayout); err != nil {
		t.Fatal(err)
	}
	u.reference = u.next
	u.log.text.Reset()
	result := u.must(t, wire.BaselineModeAuto)
	if result.plan.Decision != wire.BaselineDecisionKeep || result.plan.Observation != wire.BaselineObservationAnotherRestored {
		t.Errorf("auto ended with %+v", result.plan)
	}
	line := keepLine(result.plan)
	for _, part := range []string{digestOf(u.old), digestOf(u.next), "kast workspace prepare --replace"} {
		if !strings.Contains(line, part) || strings.Contains(line, "\n") {
			t.Errorf("the line %q does not name %s", line, part)
		}
	}
	_, err := u.try(t.Context(), wire.BaselineModeRequired)
	requireRefusal(t, err, wire.BaselineObservationAnotherRestored)
	u.requireFiles(t, held())
	u.requireSettled(t)
}

// The comment on the issue: a machine without the compiled outputs meets a policy that names them, then returns.
func TestAPolicyThatChangesAndReturnsFindsTheFirstRestore(t *testing.T) {
	u := newUsed(t)
	u.reference = u.next
	u.must(t, wire.BaselineModeAuto)
	u.reference = u.old
	if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
		t.Errorf("the return ended with %+v", result.plan)
	}
}

// The requested digest decides, whatever text names it.
func TestTheSameDigestUnderAnotherNameIsTheSameBaseline(t *testing.T) {
	u := newUsed(t)
	moved := filepath.Join(t.TempDir(), "moved")
	if err := os.Rename(u.oldLayout, moved); err != nil {
		t.Fatal(err)
	}
	u.reference = "oci:" + moved + "@" + digestOf(u.old)
	if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
		t.Errorf("the same baseline ended with %+v", result.plan)
	}
}

func TestAnUnknownFileRefusesTheReplacementByName(t *testing.T) {
	u := newUsed(t)
	own := map[string]string{
		"wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4/init.d/company.gradle": "a credential",
		library("edited", "released"):                                            "edited",
	}
	for number := range 12 {
		own["caches/modules-2/mine/"+string(rune('a'+number))] = "mine"
	}
	plant(t, u.product.workspace.GradleHome, own)
	result, err := u.replace(t.Context(), wire.BaselineModeAuto, u.next)
	if err != nil || result.plan.Decision != wire.BaselineDecisionKeep ||
		result.plan.Observation != wire.BaselineObservationUnknownFiles || result.plan.Change.Unknown.Total != 14 {
		t.Fatalf("auto ended with %+v, %v", result.plan, err)
	}
	text := describePlan(result.plan)
	for _, part := range []string{"company.gradle", "14", "SHA-1"} {
		if !strings.Contains(text, part) {
			t.Errorf("the refusal does not name %q:\n%s", part, text)
		}
	}
	_, err = u.replace(t.Context(), wire.BaselineModeRequired, u.next)
	requireRefusal(t, err, wire.BaselineObservationUnknownFiles)
	u.requireFiles(t, joined(held(), own))
	u.requireSettled(t)
	if u.product.imports != 1 || len(u.product.retired) != 0 {
		t.Errorf("a refusal made %d imports and retired %v", u.product.imports, u.product.retired)
	}
}

func TestAProjectThatUsesTheGradleHomeRefusesTheReplacementByName(t *testing.T) {
	u := newUsed(t)
	u.product.users = []wire.BaselineUser{wire.NewBaselineUser(wire.BaselineUserKindGradleDaemon, "/home/other", "process 42 builds")}
	result, err := u.replace(t.Context(), wire.BaselineModeAuto, u.next)
	if err != nil || result.plan.Observation != wire.BaselineObservationInUse ||
		!strings.Contains(describePlan(result.plan), "/home/other") {
		t.Errorf("auto ended with %+v, %v", result.plan, err)
	}
	_, err = u.replace(t.Context(), wire.BaselineModeRequired, u.next)
	requireRefusal(t, err, wire.BaselineObservationInUse)
	u.requireFiles(t, held())
}

// Another project has the files of Gradle open, and never the index of this checkout.
func TestAChangeOfTheIndexAloneAsksOnlyForThisCheckout(t *testing.T) {
	u := newUsed(t)
	reference, _ := u.publish(t, "another index", oldBaseline())
	u.mustReplace(t, reference)
	if !slices.Equal(u.product.scopes, []string{"workspace", "workspace"}) || len(u.product.retired) != 1 {
		t.Errorf("the product was asked for %v and retired %v", u.product.scopes, u.product.retired)
	}
	u.requireFiles(t, held())
	u.product.scopes = nil
	u.mustReplace(t, u.next)
	if !slices.Equal(u.product.scopes, []string{"gradle-home", "gradle-home"}) {
		t.Errorf("the product was asked for %v", u.product.scopes)
	}
}

// Every byte is verified before the first change, so a failure leaves the old state and its receipt.
func TestAFailedTransferLeavesTheOldState(t *testing.T) {
	for name, damage := range map[string]func(blob string) error{
		"an absent blob": os.Remove,
		"a changed byte": func(blob string) error {
			content, err := os.ReadFile(blob)
			if err != nil {
				return err
			}
			content[len(content)/2] ^= 1
			return errors.Join(os.Remove(blob), os.WriteFile(blob, content, 0o600))
		},
	} {
		u := newUsed(t)
		for _, candidate := range u.product.others["next"].Candidates {
			if candidate.Blob.Kind == wire.BaselineComponentKindGradleTransforms {
				if err := damage(filepath.Join(u.nextLayout, "blobs/sha256", strings.TrimPrefix(candidate.Blob.Digest, "sha256:"))); err != nil {
					t.Fatal(err)
				}
			}
		}
		if result, err := u.replace(t.Context(), wire.BaselineModeAuto, u.next); err != nil || result.plan.Decision != wire.BaselineDecisionKeep {
			t.Errorf("%s in auto ended with %+v, %v", name, result.plan, err)
		}
		var refusal *Rejection
		if _, err := u.replace(t.Context(), wire.BaselineModeRequired, u.next); !errors.As(err, &refusal) || refusal.Failure != BaselineRefused {
			t.Errorf("%s in required ended with %v", name, err)
		}
		u.requireFiles(t, held())
		u.requireSettled(t)
		if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
			t.Errorf("after %s the old baseline is %+v", name, result.plan)
		}
	}
}

// A baseline of which a part does not fit replaces nothing, because the parts of two baselines do not belong together.
func TestAPartOfABaselineReplacesNothing(t *testing.T) {
	u := newUsed(t)
	u.product.rejections[wire.BaselineComponentKindGradleTransforms] =
		wire.NewBaselineRejection(wire.BaselineMismatchGradleHome, "/a", "/b")
	result, err := u.replace(t.Context(), wire.BaselineModeAuto, u.next)
	if err != nil || result.plan.Decision != wire.BaselineDecisionKeep ||
		result.plan.Observation != wire.BaselineObservationPartlyCompatible {
		t.Errorf("auto ended with %+v, %v", result.plan, err)
	}
	u.requireFiles(t, held())
}

func TestAPlanOfAReplacementShowsItAndChangesNothing(t *testing.T) {
	u := newUsed(t)
	var out bytes.Buffer
	u.out = &out
	if err := u.showPlan(t.Context(), options{from: u.next, mode: "auto", replace: true}); err != nil {
		t.Fatal(err)
	}
	for _, part := range []string{"replace", "stays", string(wire.BaselineComponentKindGradleDistribution), "Kept:", "Discarded:", "Transfer:"} {
		if !strings.Contains(out.String(), part) {
			t.Errorf("the plan does not show %q:\n%s", part, out.String())
		}
	}
	u.requireFiles(t, held())
	u.requireSettled(t)
	if u.product.imports != 1 || len(u.product.retired) != 0 {
		t.Error("the plan changed the store")
	}
}

// A process can end after any step. The next plain preparation completes the change without the baseline.
func TestAnInterruptedReplacementIsFinishedFromEachStep(t *testing.T) {
	for done := 0; ; done++ {
		u, steps := underway(t)
		if done > len(steps) {
			return
		}
		for _, step := range steps[:done] {
			if err := step.run(t.Context()); err != nil {
				t.Fatalf("%s: %v", step.name, err)
			}
		}
		if err := os.RemoveAll(u.nextLayout); err != nil {
			t.Fatal(err)
		}
		u.reference = u.next
		if result := u.must(t, wire.BaselineModeRequired); result.receipt.Digest != digestOf(u.next) {
			t.Errorf("after %d steps the receipt is %+v", done, result.receipt)
		}
		u.requireFiles(t, changed())
		u.requireSettled(t)
		if t.Failed() {
			t.Fatalf("after %d steps, the last of which is %q", done, name(steps, done))
		}
	}
}

// The journal does not stop an ordinary Gradle build, so one can have started since the interruption.
func TestAnInterruptedReplacementWaitsForABuildOfAnotherProject(t *testing.T) {
	for done := 0; ; done++ {
		u, steps := underway(t)
		if done == len(steps) {
			return
		}
		for _, step := range steps[:done] {
			if err := step.run(t.Context()); err != nil {
				t.Fatalf("%s: %v", step.name, err)
			}
		}
		u.reference = u.next
		u.product.users = []wire.BaselineUser{wire.NewBaselineUser(wire.BaselineUserKindGradleDaemon, "/home/other", "process 42, busy")}
		home, state := files(t, u.product.workspace.GradleHome), files(t, u.store.directory)
		for _, mode := range []wire.BaselineMode{wire.BaselineModeAuto, wire.BaselineModeRequired, wire.BaselineModeOff} {
			_, err := u.try(t.Context(), mode)
			requireRefusal(t, err, wire.BaselineObservationInUse)
			if !strings.Contains(err.Error(), "/home/other") {
				t.Errorf("the refusal does not name the project: %v", err)
			}
		}
		if !maps.Equal(home, files(t, u.product.workspace.GradleHome)) || !maps.Equal(state, files(t, u.store.directory)) {
			t.Errorf("after %q a file moved while a build used the Gradle home", name(steps, done))
		}
		u.product.users = nil
		u.must(t, wire.BaselineModeRequired)
		u.requireFiles(t, changed())
		u.requireSettled(t)
	}
}

func name(steps []step, done int) string {
	if done == 0 {
		return "the journal"
	}
	return steps[done-1].name
}

// Without its staged files, a change that began returns to the old state.
func TestAReplacementWhoseFilesAreGoneReturnsToTheOldState(t *testing.T) {
	for done := 0; ; done++ {
		u, steps := underway(t)
		if done > len(steps) {
			return
		}
		for _, step := range steps[:done] {
			if err := step.run(t.Context()); err != nil {
				t.Fatalf("%s: %v", step.name, err)
			}
		}
		journal, found, err := u.store.journal()
		if err != nil {
			t.Fatal(err)
		}
		if !found {
			return
		}
		held, _, err := u.store.receipt()
		if err != nil {
			t.Fatal(err)
		}
		// From the receipt on, the staged files are not necessary.
		if complete, err := whole(journal); held.Id != journal.Receipt.Id && (err != nil || !complete) {
			t.Fatalf("the staged files are incomplete after %q: %v", name(steps, done), err)
		}
		if err := errors.Join(os.RemoveAll(journal.Staging), os.RemoveAll(u.nextLayout)); err != nil {
			t.Fatal(err)
		}
		u.reference = u.old
		result := u.must(t, wire.BaselineModeAuto)
		receipt, _, err := u.store.receipt()
		if err != nil || receipt.Digest != digestOf(u.old) && receipt.Digest != digestOf(u.next) {
			t.Errorf("after %q the receipt is %+v, %v", name(steps, done), receipt, err)
		}
		present := files(t, u.product.workspace.GradleHome)
		want := oldBaseline()
		if receipt.Digest == digestOf(u.next) {
			want = changed()
		} else if result.plan.Observation != wire.BaselineObservationAlreadyRestored {
			t.Errorf("after %q the old baseline is %+v", name(steps, done), result.plan)
		}
		for file, content := range joined(want, downloads()) {
			if file != moduleDatabase && present[file] != content {
				t.Errorf("after %q, %s holds %q, want %q", name(steps, done), file, present[file], content)
			}
		}
		u.requireSettled(t)
		if t.Failed() {
			return
		}
	}
}

// An undone change can also be interrupted.
func TestAnInterruptedReturnIsFinishedFromEachStep(t *testing.T) {
	for done := 0; ; done++ {
		u, steps := underway(t)
		for _, step := range steps[:len(steps)/2] {
			if err := step.run(t.Context()); err != nil {
				t.Fatal(err)
			}
		}
		journal, _, err := u.store.journal()
		if err != nil {
			t.Fatal(err)
		}
		if err := os.RemoveAll(journal.Staging); err != nil {
			t.Fatal(err)
		}
		back := u.undoing(u.store, journal, unknownIndex)
		if done > len(back) {
			return
		}
		for _, step := range back[:done] {
			if err := step.run(t.Context()); err != nil {
				t.Fatalf("%s: %v", step.name, err)
			}
		}
		u.reference = u.old
		if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
			t.Errorf("after %q the old baseline is %+v", name(back, done), result.plan)
		}
		present := files(t, u.product.workspace.GradleHome)
		for file, content := range joined(oldBaseline(), downloads()) {
			if file != moduleDatabase && present[file] != content {
				t.Errorf("after %q, %s holds %q, want %q", name(back, done), file, present[file], content)
			}
		}
		u.requireSettled(t)
		if t.Failed() {
			return
		}
	}
}

// underway is a used machine whose change ended right after its durable journal, and the steps that remain.
func underway(t *testing.T) (*used, []step) {
	t.Helper()
	u := newUsed(t)
	return u, u.underway(t)
}

func (u *used) underway(t *testing.T) []step {
	t.Helper()
	workspace := u.product.workspace
	r := request{mode: wire.BaselineModeRequired, reference: u.next, replace: true}
	seen, err := u.observe(t.Context(), r, workspace)
	if err != nil {
		t.Fatal(err)
	}
	journal, err := u.stage(t.Context(), u.store, seen, workspace)
	if err == nil {
		err = u.store.write(journalName, journal)
	}
	if err != nil {
		t.Fatal(err)
	}
	return u.replacing(u.store, journal, workspace.Root, new(wire.BaselineReceipt))
}

// A busy product ends the command, and the journal still needs each staged file.
func TestAResumeThatFailsKeepsItsStagedFiles(t *testing.T) {
	u, _ := underway(t)
	journal, _, err := u.store.journal()
	if err != nil {
		t.Fatal(err)
	}
	staged := files(t, journal.Staging)
	install := u.product.importing
	u.product.importing = func() wire.BaselineImport {
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeBusy, Detail: "BUSY"}
	}
	u.reference = u.next
	if _, err := u.try(t.Context(), wire.BaselineModeRequired); err == nil {
		t.Error("a busy product did not end the command")
	}
	if left := files(t, journal.Staging); !maps.Equal(left, staged) {
		t.Errorf("the staging directory holds %v", slices.Sorted(maps.Keys(left)))
	}
	u.product.importing = install
	u.must(t, wire.BaselineModeRequired)
	u.requireFiles(t, changed())
	u.requireSettled(t)
}

// The environment of the next command can name another Gradle home, and the change is still one of the first home.
func TestAnotherGradleHomeEndsTheChangeOfTheFirst(t *testing.T) {
	for done := 0; ; done++ {
		u, steps := underway(t)
		if done == len(steps) {
			return
		}
		for _, step := range steps[:done] {
			if err := step.run(t.Context()); err != nil {
				t.Fatal(err)
			}
		}
		first := u.product.workspace.GradleHome
		u.product.workspace.GradleHome = t.TempDir()
		if _, _, err := u.restore(t.Context(), request{mode: wire.BaselineModeOff}, u.product.workspace); err != nil {
			t.Fatal(err)
		}
		u.product.workspace.GradleHome = first
		u.requireFiles(t, changed())
		if want := "the donor of next"; u.product.saved != want {
			t.Errorf("after %q the saved index is from %q, want %q", name(steps, done), u.product.saved, want)
		}
	}
}

// The product refused the new index, so an interruption of the return does not remove the old one.
func TestAnInterruptedReturnAfterARejectionKeepsTheSavedIndex(t *testing.T) {
	u, _ := underway(t)
	journal, _, err := u.store.journal()
	if err != nil {
		t.Fatal(err)
	}
	saved := u.product.saved
	if err := u.undoing(u.store, journal, oldIndex)[0].run(t.Context()); err != nil {
		t.Fatal(err)
	}
	u.reference = u.old
	u.must(t, wire.BaselineModeRequired)
	u.requireFiles(t, held())
	if u.product.saved != saved {
		t.Errorf("the saved index is from %q, want %q", u.product.saved, saved)
	}
}

const launcher = "wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4/bin/gradle"

// distributed is underway with a baseline that supplies the Gradle distribution of this machine again, with one more
// file. Both trees are on the disk after the placement.
func distributed(t *testing.T) (*used, []step) {
	t.Helper()
	u := newUsed(t)
	content := nextBaseline()
	content["wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4/LICENSE"] = "terms"
	u.next, u.nextLayout = u.publish(t, "distributed", content)
	return u, u.underway(t)
}

func stepsUntil(t *testing.T, steps []step, last string) []step {
	t.Helper()
	at := slices.IndexFunc(steps, func(step step) bool { return step.name == last })
	if at < 0 {
		t.Fatalf("no step is %q", last)
	}
	return steps[:at+1]
}

// An edit can keep an old time. In either direction, only a comparison with the released file shows it.
func TestALateEditOfAReleasedFileIsNeverDeleted(t *testing.T) {
	for _, test := range []struct {
		name, last string
		gone       bool
	}{
		{"before the change goes forward", "", false},
		{"before the change returns", "the placement of GRADLE_DISTRIBUTION", true},
	} {
		u, steps := distributed(t)
		if test.last != "" {
			for _, step := range stepsUntil(t, steps, test.last) {
				if err := step.run(t.Context()); err != nil {
					t.Fatal(err)
				}
			}
		}
		home := u.product.workspace.GradleHome
		marker, err := os.Stat(filepath.Join(home, "wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4-bin.zip.ok"))
		if err != nil {
			t.Fatal(err)
		}
		plant(t, home, map[string]string{launcher: "edited"})
		if err := os.Chtimes(filepath.Join(home, launcher), marker.ModTime(), marker.ModTime()); err != nil {
			t.Fatal(err)
		}
		if test.gone {
			journal, _, err := u.store.journal()
			if err != nil {
				t.Fatal(err)
			}
			if err := os.RemoveAll(filepath.Join(journal.Staging, string(wire.BaselineComponentKindGradleModules))); err != nil {
				t.Fatal(err)
			}
		}
		if _, _, err := u.restore(t.Context(), request{mode: wire.BaselineModeOff}, u.product.workspace); err != nil {
			t.Fatal(err)
		}
		found := slices.ContainsFunc(slices.Collect(maps.Values(files(t, u.product.workspace.StoreRoot))),
			func(content string) bool { return content == "edited" })
		if !found || !strings.Contains(u.log.String(), launcher) {
			t.Errorf("%s, the edit is gone or has no name in\n%s", test.name, u.log)
		}
	}
}

// A file can appear between the last look and the rename. It is never deleted.
func TestAFileThatAppearsDuringTheChangeIsKeptAndNamed(t *testing.T) {
	u, _ := underway(t)
	plant(t, u.product.workspace.GradleHome, map[string]string{"caches/modules-2/late.txt": "mine"})
	u.reference = u.next
	u.must(t, wire.BaselineModeRequired)
	u.requireFiles(t, changed())
	kept := files(t, u.store.directory)
	if !slices.ContainsFunc(slices.Collect(maps.Keys(kept)), func(name string) bool {
		return strings.HasPrefix(name, keptPrefix) && strings.HasSuffix(name, "caches/modules-2/late.txt")
	}) || !strings.Contains(u.log.String(), "late.txt") {
		t.Errorf("the state directory holds %v, and the log is\n%s", kept, u.log)
	}
}

// The plan is minutes old when the download ends, so the last look decides.
func TestWhatAppearsDuringTheDownloadRefusesTheReplacement(t *testing.T) {
	edited := "wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4/bin/gradle"
	for observation, appear := range map[wire.BaselineObservation]func(u *used){
		wire.BaselineObservationUnknownFiles: func(u *used) {
			plant(t, u.product.workspace.GradleHome, map[string]string{"caches/build-cache-1/notes.txt": "mine"})
		},
		wire.BaselineObservationInUse: func(u *used) {
			u.product.users = []wire.BaselineUser{wire.NewBaselineUser(wire.BaselineUserKindHost, "/home/other", "it runs")}
		},
	} {
		u := newUsed(t)
		ask := u.effects.Ask
		u.effects.Ask = func(ctx context.Context, gradleHome string, arguments ...string) ([]byte, error) {
			if arguments[0] == "vacate" && arguments[2] == "stop" {
				appear(u)
			}
			return ask(ctx, gradleHome, arguments...)
		}
		_, err := u.replace(t.Context(), wire.BaselineModeRequired, u.next)
		requireRefusal(t, err, observation)
		u.requireSettled(t)
		if got := files(t, u.product.workspace.GradleHome)[library("lib", "old")]; got != "old" || u.product.imports != 1 {
			t.Errorf("%s changed the machine", observation)
		}
	}

	// An edit of a released file can keep its time, and only the bytes of the new baseline show it.
	u := newUsed(t)
	files := oldBaseline()
	files["wrapper/dists/gradle-9.9.4-bin/h4sh/gradle-9.9.4/LICENSE"] = "terms"
	reference, _ := u.publish(t, "distribution", files)
	plant(t, u.product.workspace.GradleHome, map[string]string{edited: "edited"})
	result, err := u.replace(t.Context(), wire.BaselineModeAuto, reference)
	if err != nil || result.plan.Observation != wire.BaselineObservationUnknownFiles ||
		!strings.Contains(describePlan(result.plan), edited) {
		t.Errorf("the edit gives %+v, %v", result.plan, err)
	}
	u.requireFiles(t, joined(held(), map[string]string{edited: "edited"}))
}

// The product reads the index before anything moves, so a rejection leaves the old state.
func TestARejectedIndexLeavesTheOldState(t *testing.T) {
	u := newUsed(t)
	saved := u.product.saved
	u.product.importing = func() wire.BaselineImport {
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeRejected, Detail: "RUNTIME_MISMATCH"}
	}
	result, err := u.replace(t.Context(), wire.BaselineModeAuto, u.next)
	if err != nil || result.plan.Decision != wire.BaselineDecisionKeep ||
		result.plan.Observation != wire.BaselineObservationIndexRejected {
		t.Errorf("auto ended with %+v, %v", result.plan, err)
	}
	u.requireFiles(t, held())
	u.requireSettled(t)
	if u.product.saved != saved || len(u.product.retired) != 0 {
		t.Errorf("the saved index is from %q, and the product retired %v", u.product.saved, u.product.retired)
	}
	if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
		t.Errorf("the old baseline is %+v", result.plan)
	}
}

// A file system can refuse to move a directory, as the layers of a container image do. Nothing else changed before that.
func TestATargetThatCannotMoveLeavesTheOldState(t *testing.T) {
	u, _ := underway(t)
	journal, _, err := u.store.journal()
	if err != nil {
		t.Fatal(err)
	}
	elsewhere, err := os.MkdirTemp("/dev/shm", "kast-")
	if err != nil {
		t.Skip("this machine has no second file system")
	}
	t.Cleanup(func() { os.RemoveAll(elsewhere) })
	if err := os.Symlink(elsewhere, *journal.Retired); err != nil {
		t.Fatal(err)
	}
	saved := u.product.saved
	var refused *spoiled
	if _, err := u.change(t.Context(), u.store, journal, u.product.workspace.Root, oldIndex); !errors.As(err, &refused) ||
		!strings.Contains(refused.detail, "cannot move") {
		t.Errorf("the change ended with %v", err)
	}
	u.requireFiles(t, held())
	u.requireSettled(t)
	if u.product.saved != saved || len(u.product.retired) != 0 {
		t.Errorf("the saved index is from %q, and %v was retired", u.product.saved, u.product.retired)
	}
}

// Another checkout finishes an interrupted change in every mode. When the first one cannot be read, it goes back.
func TestAnotherCheckoutEndsAnInterruptedReplacement(t *testing.T) {
	for name, test := range map[string]struct {
		unreadable bool
		want       map[string]string
	}{
		"a readable checkout":    {false, changed()},
		"an unreadable checkout": {true, held()},
	} {
		u, steps := underway(t)
		for _, step := range steps[:len(steps)/2] {
			if err := step.run(t.Context()); err != nil {
				t.Fatal(err)
			}
		}
		first := u.product.workspace.Root
		other := u.product.workspace
		other.Root = t.TempDir()
		u.directory = other.Root
		ask := u.effects.Ask
		u.effects.Ask = func(ctx context.Context, gradleHome string, arguments ...string) ([]byte, error) {
			if test.unreadable && arguments[0] == "describe" && arguments[1] == first {
				return nil, errors.New("invalid kast-baseline.json")
			}
			return ask(ctx, gradleHome, arguments...)
		}
		if _, _, err := u.restore(t.Context(), request{mode: wire.BaselineModeOff}, other); err != nil {
			t.Errorf("%s: %v", name, err)
		}
		u.requireFiles(t, test.want)
		u.requireSettled(t)
		if slices.Contains(u.product.retired, other.Root) {
			t.Errorf("%s: the workspace of the other checkout was retired", name)
		}
	}
}

// A plain command on a complete machine needs no network, so only --replace reads a name again.
func TestAMovedNameChangesTheMachineOnlyOnRequest(t *testing.T) {
	u := newUsed(t)
	name := "oci:" + filepath.Join(t.TempDir(), "named")
	if err := os.Symlink(u.oldLayout, strings.TrimPrefix(name, "oci:")); err != nil {
		t.Fatal(err)
	}
	u.reference = name
	if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
		t.Errorf("the name of the same baseline gives %+v", result.plan)
	}
	if err := errors.Join(os.Remove(strings.TrimPrefix(name, "oci:")),
		os.Symlink(u.nextLayout, strings.TrimPrefix(name, "oci:"))); err != nil {
		t.Fatal(err)
	}
	if result := u.must(t, wire.BaselineModeAuto); result.plan.Observation != wire.BaselineObservationAlreadyRestored {
		t.Errorf("the moved name gives %+v", result.plan)
	}
	u.mustReplace(t, name)
	u.requireFiles(t, changed())
}

// A receipt of an older Kast has no record of earlier restores.
func TestAReceiptOfAnOlderKastIsReplaced(t *testing.T) {
	u := newUsed(t)
	receipt, _, err := u.store.receipt()
	if err != nil || receipt.Earlier != nil {
		t.Fatalf("a first restore has earlier ones: %+v, %v", receipt.Earlier, err)
	}
	u.mustReplace(t, u.next)
	u.requireFiles(t, changed())
}

// A part that somebody deleted is restored again, and the receipt still names the parts that stayed.
func TestARepeatedRestoreKeepsTheRecordOfTheFirst(t *testing.T) {
	u := newUsed(t)
	if err := os.RemoveAll(filepath.Join(u.product.workspace.GradleHome, "jdks")); err != nil {
		t.Fatal(err)
	}
	u.must(t, wire.BaselineModeAuto)
	u.requireFiles(t, held())
	if result := u.must(t, wire.BaselineModeRequired); result.plan.Observation != wire.BaselineObservationAlreadyRestored ||
		result.receipt.Donor != "the donor of old" {
		t.Errorf("the repaired baseline is %+v with %+v", result.plan, result.receipt)
	}
}

// Without a file in the way, a replacement is a restore.
func TestAReplacementOnAnEmptyMachineIsARestore(t *testing.T) {
	f := newFixture(t)
	f.product.used = true
	result, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference, replace: true},
		f.product.workspace)
	if err != nil || len(result.receipt.Restored) != 6 || len(f.product.retired) != 0 {
		t.Errorf("the restore ended with %+v, %v", result, err)
	}
	f.requireFiles(t, wholeFiles)
}

// obstructed puts a target that the next move of this kind cannot reach, and the target itself, as another Gradle does.
func (u *used) obstructed(t *testing.T, kind wire.BaselineComponentKind, target map[string]string) {
	t.Helper()
	journal, _, err := u.store.journal()
	if err != nil {
		t.Fatal(err)
	}
	elsewhere, err := os.MkdirTemp("/dev/shm", "kast-")
	if err != nil {
		t.Skip("this machine has no second file system")
	}
	t.Cleanup(func() { os.RemoveAll(elsewhere) })
	plant(t, u.product.workspace.GradleHome, target)
	if err := os.Symlink(elsewhere, filepath.Join(*journal.Retired, string(kind)+"-1")); err != nil {
		t.Fatal(err)
	}
}

// Only the process that wrote the journal knows that the saved index is still the old one.
func TestAReturnAfterAnInterruptedImportRemovesTheNewIndex(t *testing.T) {
	u, steps := underway(t)
	for _, step := range stepsUntil(t, steps, "the import of the index") {
		if err := step.run(t.Context()); err != nil {
			t.Fatal(err)
		}
	}
	u.obstructed(t, wire.BaselineComponentKindGradleModules, map[string]string{library("lib", "again"): "again"})
	if _, _, err := u.restore(t.Context(), request{mode: wire.BaselineModeOff}, u.product.workspace); err != nil {
		t.Fatalf("%v\n%s", err, u.log)
	}
	if receipt, _, err := u.store.receipt(); err != nil || receipt.Digest != digestOf(u.old) || u.product.saved != "" {
		t.Errorf("the receipt is %+v, %v, and the saved index is from %q", receipt, err, u.product.saved)
	}
	u.requireSettled(t)
}

// The checkout of the change is gone, and the one that ends it has a workspace with another Gradle home.
func TestACheckoutWithAnotherGradleHomeEndsTheChangeOfOneThatIsGone(t *testing.T) {
	for name, test := range map[string]struct {
		gone  bool
		saved string
		want  map[string]string
	}{
		"forward": {false, "the donor of next", changed()},
		"back":    {true, "", held()},
	} {
		u, steps := underway(t)
		for _, step := range stepsUntil(t, steps, "the import of the index") {
			if err := step.run(t.Context()); err != nil {
				t.Fatal(err)
			}
		}
		journal, _, err := u.store.journal()
		if err != nil {
			t.Fatal(err)
		}
		if err := os.RemoveAll(u.product.workspace.Root); err != nil {
			t.Fatal(err)
		}
		if test.gone {
			if err := os.RemoveAll(journal.Staging); err != nil {
				t.Fatal(err)
			}
		}
		other := u.product.workspace
		other.Root, other.GradleHome = t.TempDir(), t.TempDir()
		u.product.homes = map[string]string{other.Root: other.GradleHome}
		u.directory = other.Root
		if _, _, err := u.restore(t.Context(), request{mode: wire.BaselineModeOff}, other); err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		u.requireFiles(t, test.want)
		u.requireSettled(t)
		if u.product.saved != test.saved {
			t.Errorf("%s: the saved index is from %q, want %q", name, u.product.saved, test.saved)
		}
	}
}

// The wrapper of another project can be at work while the change returns. A tree without its marker is no download.
func TestAnIncompleteDistributionIsNotCarried(t *testing.T) {
	u, steps := distributed(t)
	for _, step := range stepsUntil(t, steps, "the retirement of GRADLE_DISTRIBUTION") {
		if err := step.run(t.Context()); err != nil {
			t.Fatal(err)
		}
	}
	journal, _, err := u.store.journal()
	if err != nil {
		t.Fatal(err)
	}
	if err := os.RemoveAll(filepath.Join(journal.Staging, string(wire.BaselineComponentKindGradleModules))); err != nil {
		t.Fatal(err)
	}
	const partial = "wrapper/dists/gradle-8.1-bin/h4sh/gradle-8.1/bin/gradle"
	plant(t, u.product.workspace.GradleHome, map[string]string{partial: "partly unpacked"})
	if _, _, err := u.restore(t.Context(), request{mode: wire.BaselineModeOff}, u.product.workspace); err != nil {
		t.Fatal(err)
	}
	if _, found := files(t, u.product.workspace.GradleHome)[partial]; found {
		t.Error("the Gradle home holds the incomplete distribution")
	}
	kept := slices.ContainsFunc(slices.Sorted(maps.Keys(files(t, u.store.directory))), func(name string) bool {
		return strings.HasPrefix(name, keptPrefix) && strings.HasSuffix(name, partial)
	})
	if !kept || !strings.Contains(u.log.String(), "gradle-8.1-bin") {
		t.Errorf("the incomplete distribution is gone or has no name in\n%s", u.log)
	}
}
