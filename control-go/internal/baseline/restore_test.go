package baseline

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json/v2"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/amichne/kast/frontend/internal/baseline/source"
	"github.com/amichne/kast/frontend/internal/wire"
)

const testGradle = "9.9.4"

var wholeFiles = map[string]string{
	"wrapper/dists/gradle-9.9.4-bin/hash/gradle-9.9.4/bin/gradle": "#!/bin/sh\n",
	"caches/modules-2/files-2.1/org.example/lib/1.0/sha/lib.jar":  "library",
	"caches/9.9.4/generated-gradle-jars/gradle-api-9.9.4.jar":     "api",
	"caches/9.9.4/transforms/0123/transformed/lib.jar":            "transformed",
	"jdks/temurin-21/bin/java":                                    "java",
	"jdks/temurin-21/.ready":                                      "",
}

// planted is the time of every file, because the order of a map decides nothing about a Gradle home.
var planted = time.Date(2027, 1, 1, 0, 0, 0, 0, time.UTC)

func plant(t *testing.T, root string, files map[string]string) {
	t.Helper()
	for name, content := range files {
		path := filepath.Join(root, filepath.FromSlash(name))
		if err := errors.Join(os.MkdirAll(filepath.Dir(path), 0o700), os.WriteFile(path, []byte(content), 0o600),
			os.Chtimes(path, planted, planted)); err != nil {
			t.Fatal(err)
		}
	}
}

// product answers the private requests as the installed Kast does for one machine. Its compatibility decision is an
// input here, because the product's own tests cover it.
type product struct {
	t                     *testing.T
	workspace             wire.BaselineWorkspace
	assessment            wire.BaselineAssessment
	rejections            map[wire.BaselineComponentKind]wire.BaselineRejection
	importing             func() wire.BaselineImport
	imports, wrongImports int
	importedFor           []string
	// others are the answers for the baselines that publish made, by their config document.
	others map[string]wire.BaselineAssessment
	// used makes the product observe what this machine already holds.
	used bool
	// users are the processes that this checkout may not stop.
	users []wire.BaselineUser
	// scopes are the parts of the machine whose users a replacement asked for.
	scopes []string
	// retired are the workspaces that made place for another index, and saved is the donor of the saved index.
	retired  []string
	imported string
	saved    string
	// homes are the Gradle homes that the workspaces of other checkouts record. The product uses these whatever the
	// environment names.
	homes map[string]string
	// indexHome is the Gradle home that each index names, and the saved index is for it.
	indexHome  string
	obstacles  []wire.BaselineObstacle
	modelReuse []wire.ManagedImportReuse
}

func (p *product) ask(_ context.Context, gradleHome string, arguments ...string) ([]byte, error) {
	if gradleHome == "" {
		gradleHome = p.workspace.GradleHome
	}
	if recorded, found := p.homes[arguments[1]]; found {
		gradleHome = recorded
	}
	switch arguments[0] {
	case "describe":
		described := p.workspace
		described.Root, described.GradleHome = arguments[1], gradleHome
		return json.Marshal(described)
	case "assess":
		config, err := os.ReadFile(arguments[2])
		if err != nil {
			return nil, err
		}
		assessment, found := p.others[string(config)]
		if !found {
			assessment = p.assessment
		}
		answer := assessment
		answer.Candidates = nil
		for _, candidate := range assessment.Candidates {
			if rejection, found := p.rejections[candidate.Blob.Kind]; found {
				candidate.Rejections = []wire.BaselineRejection{rejection}
			} else if p.used && !slices.Contains(arguments[3:], string(candidate.Blob.Kind)) {
				candidate.Rejections = p.occupied(candidate.Blob.Kind)
			}
			answer.Candidates = append(answer.Candidates, candidate)
		}
		return json.Marshal(answer)
	case "vacate":
		p.scopes = append(p.scopes, arguments[3])
		return json.Marshal(wire.BaselineVacancy{SchemaVersion: 1, Users: some(p.users)})
	case "occupants":
		if arguments[2] != p.indexHome {
			p.t.Errorf("the product was asked who uses %s", arguments[2])
		}
		return json.Marshal(wire.BaselineVacancy{SchemaVersion: 1, Users: some(p.users)})
	case "retire":
		p.retired = append(p.retired, arguments[1])
		p.workspace.Prepared = false
		return json.Marshal(wire.BaselineRetirement{SchemaVersion: 1, Outcome: wire.BaselineRetirementOutcomeRetired})
	case "discard":
		if arguments[2] == p.indexHome {
			p.saved, p.workspace.Seedable = "", false
		}
		return json.Marshal(wire.BaselineRetirement{SchemaVersion: 1, Outcome: wire.BaselineRetirementOutcomeRetired})
	case "import":
		p.imports++
		p.imported = arguments[2]
		p.importedFor = append(p.importedFor, arguments[1])
		if content, err := os.ReadFile(arguments[2]); err != nil || !bytes.HasPrefix(content, []byte("PK")) {
			p.wrongImports++
		}
		answer := p.importing()
		if arguments[4] == "replace" {
			gradleHome = arguments[5]
		}
		if gradleHome != p.indexHome {
			answer = wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeRejected, Detail: "GRADLE_HOME"}
		}
		if answer.Outcome == wire.BaselineImportOutcomeInstalled {
			p.workspace.Seedable, p.saved = true, answer.Donor
		}
		return json.Marshal(answer)
	case "indexing":
		scan := wire.BaselineScan{Providers: 1, Scanned: 9}
		return json.Marshal(wire.BaselineIndexing{SchemaVersion: 1, Scans: 1, Library: scan, Jdk: scan,
			Obstacles: p.obstacles, ModelReuse: p.modelReuse, Uncompared: []string{".gradle", "__pycache__", "build"}})
	default:
		return nil, errors.New("unexpected request " + arguments[0])
	}
}

// occupied is what prevents a restore beside the files and the index of this machine.
func (p *product) occupied(kind wire.BaselineComponentKind) []wire.BaselineRejection {
	reason, held := wire.BaselineMismatchTargetOccupied, false
	if kind == wire.BaselineComponentKindWorkspaceIndex {
		reason, held = wire.BaselineMismatchWorkspaceExists, p.workspace.Prepared
	} else if selected, err := selection(kind, testGradle); err != nil {
		p.t.Error(err)
	} else if held, err = exists(filepath.Join(p.workspace.GradleHome, filepath.FromSlash(selected.Root()))); err != nil {
		p.t.Error(err)
	}
	if !held {
		return []wire.BaselineRejection{}
	}
	return []wire.BaselineRejection{wire.NewBaselineRejection(reason, "absent", "present")}
}

// journalled is a log that parallel transfers can write.
type journalled struct {
	mutex sync.Mutex
	text  bytes.Buffer
}

func (l *journalled) Write(raw []byte) (int, error) {
	l.mutex.Lock()
	defer l.mutex.Unlock()
	return l.text.Write(raw)
}

func (l *journalled) String() string {
	l.mutex.Lock()
	defer l.mutex.Unlock()
	return l.text.String()
}

type fixture struct {
	*invocation
	product   *product
	store     store
	reference string
	layout    string
	log       *journalled
}

// newFixture packs a small Gradle home and an index into a real layout, and describes an empty machine.
func newFixture(t *testing.T) *fixture {
	t.Helper()
	directory := t.TempDir()
	log := &journalled{}
	machine := wire.BaselineWorkspace{
		SchemaVersion: 1, Root: filepath.Join(directory, "checkout"), Platform: "linux-x86_64",
		StoreRoot: filepath.Join(directory, "store"), GradleHome: filepath.Join(directory, "store/shared/gradle"),
		GradleVersion: testGradle, Machine: "machine", Settings: wire.BaselineSettings{Trust: wire.BaselineTrustDigestPin},
	}
	p := &product{t: t, workspace: machine, indexHome: machine.GradleHome, rejections: map[wire.BaselineComponentKind]wire.BaselineRejection{},
		others: map[string]wire.BaselineAssessment{}}
	p.importing = func() wire.BaselineImport {
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeInstalled, Donor: "donor"}
	}
	i := &invocation{directory: machine.Root, environment: map[string]string{}, out: io.Discard, effects: Effects{
		Ask: p.ask, Log: log, Pause: func(context.Context, time.Duration) {},
		Credential: func(string) (string, string, bool) { return "", "", false },
	}}
	f := &fixture{invocation: i, product: p, store: openStore(machine.StoreRoot), log: log}
	f.reference, f.layout = f.publish(t, "{}", wholeFiles)
	p.assessment = p.others["{}"]
	p.others = map[string]wire.BaselineAssessment{}
	return f
}

// publish packs the files and an index of this name into a real layout. Its config document is the name.
func (f *fixture) publish(t *testing.T, name string, content map[string]string) (reference, layout string) {
	t.Helper()
	directory := t.TempDir()
	donor, private := filepath.Join(directory, "donor"), filepath.Join(directory, "private")
	plant(t, donor, content)
	if err := os.Mkdir(private, 0o700); err != nil {
		t.Fatal(err)
	}
	index := filepath.Join(private, "index.zip")
	file, err := os.Create(index)
	if err != nil {
		t.Fatal(err)
	}
	archive := zip.NewWriter(file)
	entry, err := archive.Create("manifest.json")
	if err == nil {
		_, err = entry.Write([]byte(name))
	}
	if err := errors.Join(err, archive.Close(), file.Close()); err != nil {
		t.Fatal(err)
	}
	producer := f.product.workspace
	producer.GradleHome, producer.Settings.GradleBuildCache = donor, true
	blobs, layers, err := f.pack(t.Context(), producer, private, index)
	if err != nil {
		t.Fatal(err)
	}
	assessment := wire.BaselineAssessment{SchemaVersion: 1, Outcome: wire.BaselineAssessmentOutcomeAssessed,
		Source: wire.NewBaselineSource("https://example.org/a", "abc"), GradleVersion: testGradle}
	for _, blob := range blobs {
		requires := []wire.BaselineComponentKind{}
		switch blob.Kind {
		case wire.BaselineComponentKindWorkspaceIndex:
			requires = slices.DeleteFunc(slices.Clone(gradleComponents), func(kind wire.BaselineComponentKind) bool {
				return kind == wire.BaselineComponentKindGradleBuildCache
			})
		case wire.BaselineComponentKindGradleTransforms:
			requires = []wire.BaselineComponentKind{wire.BaselineComponentKindGradleModules}
		case wire.BaselineComponentKindGradleDistribution, wire.BaselineComponentKindGradleModules,
			wire.BaselineComponentKindGradleGeneratedJars, wire.BaselineComponentKindGradleJdks,
			wire.BaselineComponentKindGradleBuildCache:
		}
		assessment.Candidates = append(assessment.Candidates,
			wire.NewBaselineCandidate(blob, requires, []wire.BaselineRejection{}))
	}
	f.product.others[name] = assessment
	layout = filepath.Join(directory, "layout")
	digest, err := source.WriteLayout(layout,
		source.Variant{Platform: producer.Platform, StoreRoot: producer.StoreRoot}, []byte(name), layers)
	if err != nil {
		t.Fatal(err)
	}
	return "oci:" + layout + "@" + digest, layout
}

func (f *fixture) try(ctx context.Context, mode wire.BaselineMode) (settled, error) {
	result, _, err := f.restore(ctx, request{mode: mode, reference: f.reference}, f.product.workspace)
	return result, err
}

func (f *fixture) must(t *testing.T, mode wire.BaselineMode) settled {
	t.Helper()
	result, err := f.try(t.Context(), mode)
	if err != nil {
		t.Fatalf("%v\n%s", err, f.log)
	}
	return result
}

func files(t *testing.T, root string) map[string]string {
	t.Helper()
	found := map[string]string{}
	err := filepath.WalkDir(root, func(path string, entry os.DirEntry, err error) error {
		if errors.Is(err, os.ErrNotExist) {
			return nil
		}
		if err != nil || entry.IsDir() {
			return err
		}
		content, err := os.ReadFile(path)
		name, _ := filepath.Rel(root, path)
		found[filepath.ToSlash(name)] = string(content)
		return err
	})
	if err != nil {
		t.Fatal(err)
	}
	return found
}

func (f *fixture) requireFiles(t *testing.T, want map[string]string) {
	t.Helper()
	got := files(t, f.product.workspace.GradleHome)
	for name, content := range got {
		if _, found := want[name]; !found {
			t.Errorf("the Gradle home has %s with %q", name, content)
		}
	}
	for name, content := range want {
		if got[name] != content {
			t.Errorf("%s holds %q, want %q", name, got[name], content)
		}
	}
}

// requireSettled proves that no staging and no journal stays behind.
func (f *fixture) requireSettled(t *testing.T) {
	t.Helper()
	entries, err := os.ReadDir(f.store.directory)
	if err != nil {
		t.Fatal(err)
	}
	for _, entry := range entries {
		if entry.Name() != lockName && entry.Name() != receiptName {
			t.Errorf("%s stays in the state directory", entry.Name())
		}
	}
	if f.product.wrongImports > 0 {
		t.Errorf("%d imports had no index archive", f.product.wrongImports)
	}
}

func requireRefusal(t *testing.T, err error, observation wire.BaselineObservation) {
	t.Helper()
	var refusal *Rejection
	if !errors.As(err, &refusal) || refusal.Failure != BaselineRefused ||
		!strings.HasPrefix(refusal.Detail, string(observation)+":") || refusal.Next == "" {
		t.Errorf("the error is %v, want a refusal for %s with a next action", err, observation)
	}
}

func TestARestoreIsCompleteAndASecondOneTransfersNothing(t *testing.T) {
	f := newFixture(t)
	first := f.must(t, wire.BaselineModeRequired)
	if first.plan.Decision != wire.BaselineDecisionReuse || first.receipt.Donor != "donor" || len(first.receipt.Restored) != 6 {
		t.Errorf("the restore ended with %+v", first)
	}
	f.requireFiles(t, wholeFiles)
	f.requireSettled(t)

	// The baseline is gone and the workspace exists, so only the receipt can answer.
	if err := os.RemoveAll(f.layout); err != nil {
		t.Fatal(err)
	}
	f.product.workspace.Prepared = true
	again := f.must(t, wire.BaselineModeRequired)
	if again.plan.Observation != wire.BaselineObservationAlreadyRestored || again.plan.TransferBytes != 0 {
		t.Errorf("the second preparation planned %+v", again.plan)
	}
	if f.product.imports != 1 {
		t.Errorf("the index was imported %d times", f.product.imports)
	}
}

// A process can end after any durable step. The next one completes the same restore without the baseline.
func TestAnInterruptedCommitIsFinishedWithoutTheBaseline(t *testing.T) {
	for moved := range 5 {
		f := newFixture(t)
		workspace := f.product.workspace
		release, _, err := f.store.lock(t.Context(), io.Discard)
		if err != nil {
			t.Fatal(err)
		}
		seen, err := f.observe(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference}, workspace)
		if err != nil {
			t.Fatal(err)
		}
		journal, err := f.stage(t.Context(), f.store, seen, workspace)
		if err == nil {
			err = f.store.write(journalName, journal)
		}
		if err != nil {
			t.Fatal(err)
		}
		for _, move := range journal.Moves[:moved] {
			if occupied, err := place(move); occupied || err != nil {
				t.Fatal(occupied, err)
			}
		}
		release()
		if err := os.RemoveAll(f.layout); err != nil {
			t.Fatal(err)
		}
		// The interrupted process can also have written a part of its receipt.
		plant(t, f.store.directory, map[string]string{stagingPrefix + "older/part": "x"})
		result := f.must(t, wire.BaselineModeRequired)
		if len(result.receipt.Restored) != 6 || result.receipt.Id != journal.Receipt.Id {
			t.Errorf("after %d moves the restore ended with %+v", moved, result.receipt)
		}
		f.requireFiles(t, wholeFiles)
		f.requireSettled(t)
	}
}

// A build without its own build logic leaves Gradle's directory for generated archives empty.
func TestAComponentWithoutAFileIsNoPartOfTheBaseline(t *testing.T) {
	f := newFixture(t)
	home, private := t.TempDir(), t.TempDir()
	plant(t, home, wholeFiles)
	archives := filepath.Join(home, "caches/9.9.4/generated-gradle-jars")
	if err := os.RemoveAll(archives); err != nil {
		t.Fatal(err)
	}
	plant(t, archives, map[string]string{"generated-gradle-jars.lock": "lock"})
	producer := f.product.workspace
	producer.GradleHome = home
	blobs, layers, err := f.pack(t.Context(), producer, private, emptyIndex(t, private))
	if err != nil {
		t.Fatal(err)
	}
	if len(blobs) != 5 || len(layers) != 5 || slices.ContainsFunc(blobs, func(blob wire.BaselineBlob) bool {
		return blob.Kind == wire.BaselineComponentKindGradleGeneratedJars
	}) {
		t.Errorf("the baseline has %+v", blobs)
	}
}

func emptyIndex(t *testing.T, directory string) string {
	t.Helper()
	index := filepath.Join(directory, "index.zip")
	file, err := os.Create(index)
	if err == nil {
		err = errors.Join(zip.NewWriter(file).Close(), file.Close())
	}
	if err != nil {
		t.Fatal(err)
	}
	return index
}

// The entries are compiled classes of the repository, so only its policy puts them into a baseline.
func TestThePolicyPutsTheBuildCacheIntoTheBaseline(t *testing.T) {
	for _, wanted := range []bool{false, true} {
		f := newFixture(t)
		home, private := t.TempDir(), t.TempDir()
		plant(t, home, wholeFiles)
		plant(t, home, map[string]string{"caches/build-cache-1/0123456789abcdef0123456789abcdef": "classes"})
		producer := f.product.workspace
		producer.GradleHome, producer.Settings.GradleBuildCache = home, wanted
		blobs, _, err := f.pack(t.Context(), producer, private, emptyIndex(t, private))
		if err != nil {
			t.Fatal(err)
		}
		if held := slices.ContainsFunc(blobs, func(blob wire.BaselineBlob) bool {
			return blob.Kind == wire.BaselineComponentKindGradleBuildCache
		}); held != wanted {
			t.Errorf("with the setting %v, the baseline has %+v", wanted, blobs)
		}
	}
}

func TestAnInterruptedCommitWhoseFilesAreGoneStartsAgain(t *testing.T) {
	f := newFixture(t)
	seen, err := f.observe(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference}, f.product.workspace)
	if err == nil {
		err = os.MkdirAll(f.store.directory, 0o700)
	}
	if err != nil {
		t.Fatal(err)
	}
	journal, err := f.stage(t.Context(), f.store, seen, f.product.workspace)
	if err == nil {
		err = errors.Join(f.store.write(journalName, journal), os.RemoveAll(journal.Staging))
	}
	if err != nil {
		t.Fatal(err)
	}
	if result := f.must(t, wire.BaselineModeRequired); result.receipt.Id == journal.Receipt.Id {
		t.Error("the restore reported files that are gone")
	}
	f.requireFiles(t, wholeFiles)
	f.requireSettled(t)
}

func TestARejectedIndexChangesNothing(t *testing.T) {
	for _, mode := range []wire.BaselineMode{wire.BaselineModeAuto, wire.BaselineModeRequired} {
		f := newFixture(t)
		f.product.importing = func() wire.BaselineImport {
			return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeRejected, Detail: "damaged"}
		}
		_, err := f.try(t.Context(), mode)
		requireRefusal(t, err, wire.BaselineObservationIndexRejected)
		f.requireFiles(t, map[string]string{})
		f.requireSettled(t)
		if _, found, _ := f.store.receipt(); found {
			t.Error("a rejected index left a receipt")
		}
	}
}

// An index can lose its place to a workspace that another command made. The Gradle files stay useful.
func TestADisplacedIndexLeavesTheGradleFiles(t *testing.T) {
	f := newFixture(t)
	f.product.importing = func() wire.BaselineImport {
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeDisplaced,
			Detail: string(wire.BaselineMismatchWorkspaceExists)}
	}
	result := f.must(t, wire.BaselineModeAuto)
	if result.receipt.Donor != "" || len(result.receipt.Restored) != 5 || len(result.receipt.Rejected) != 1 ||
		result.receipt.Rejected[0].Rejections[0].Reason != wire.BaselineMismatchWorkspaceExists {
		t.Errorf("the receipt is %+v", result.receipt)
	}
	f.requireFiles(t, wholeFiles)
	f.requireSettled(t)

	_, err := f.try(t.Context(), wire.BaselineModeRequired)
	requireRefusal(t, err, wire.BaselineObservationPartlyCompatible)
}

// A target that appeared after the plan keeps its files, and what needs the lost component is not restored.
func TestAnOccupiedTargetIsNeverReplaced(t *testing.T) {
	f := newFixture(t)
	own := map[string]string{"caches/modules-2/own": "local"}
	ask := f.effects.Ask
	f.effects.Ask = func(ctx context.Context, gradleHome string, arguments ...string) ([]byte, error) {
		if arguments[0] == "assess" {
			plant(t, f.product.workspace.GradleHome, own)
		}
		return ask(ctx, gradleHome, arguments...)
	}
	result := f.must(t, wire.BaselineModeAuto)
	if f.product.imports != 0 {
		t.Error("an index was imported without the libraries that it needs")
	}
	var reasons []wire.BaselineMismatch
	for _, rejected := range result.receipt.Rejected {
		reasons = append(reasons, rejected.Rejections[0].Reason)
	}
	if want := []wire.BaselineMismatch{wire.BaselineMismatchTargetOccupied, wire.BaselineMismatchRequirementUnmet,
		wire.BaselineMismatchRequirementUnmet}; !slices.Equal(reasons, want) {
		t.Errorf("the reasons are %v, want %v", reasons, want)
	}
	f.requireFiles(t, map[string]string{
		"caches/modules-2/own": "local",
		"wrapper/dists/gradle-9.9.4-bin/hash/gradle-9.9.4/bin/gradle": "#!/bin/sh\n",
		"caches/9.9.4/generated-gradle-jars/gradle-api-9.9.4.jar":     "api",
		"jdks/temurin-21/bin/java":                                    "java",
		"jdks/temurin-21/.ready":                                      "",
	})
	f.requireSettled(t)
}

func TestATargetThatAppearsAfterTheImportDropsTheIndexFromTheReceipt(t *testing.T) {
	f := newFixture(t)
	f.product.importing = func() wire.BaselineImport {
		plant(t, f.product.workspace.GradleHome, map[string]string{"caches/modules-2/own": "local"})
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeInstalled, Donor: "donor"}
	}
	result := f.must(t, wire.BaselineModeAuto)
	if result.receipt.Donor != "" || len(result.receipt.Restored) != 3 || len(result.receipt.Rejected) != 3 {
		t.Errorf("the receipt is %+v", result.receipt)
	}
	f.requireSettled(t)
}

func TestDamagedBytesAreRefusedInEachModeAndLeaveNothing(t *testing.T) {
	for _, mode := range []wire.BaselineMode{wire.BaselineModeAuto, wire.BaselineModeRequired} {
		f := newFixture(t)
		digest := strings.TrimPrefix(f.product.assessment.Candidates[1].Blob.Digest, "sha256:")
		path := filepath.Join(f.layout, "blobs", "sha256", digest)
		content, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		content[len(content)/2] ^= 1
		if err := errors.Join(os.Remove(path), os.WriteFile(path, content, 0o600)); err != nil {
			t.Fatal(err)
		}
		_, err = f.try(t.Context(), mode)
		requireRefusal(t, err, wire.BaselineObservationDigestMismatch)
		f.requireFiles(t, map[string]string{})
		f.requireSettled(t)
	}
}

// The digest of a layer is right, and the manifest makes another claim about its files.
func TestAManifestThatDisagreesWithItsLayersIsRefused(t *testing.T) {
	for name, change := range map[string]func(*wire.BaselineBlob){
		"content": func(blob *wire.BaselineBlob) { blob.Content = strings.Repeat("0", 64) },
		"entries": func(blob *wire.BaselineBlob) { blob.Entries++ },
		"size":    func(blob *wire.BaselineBlob) { blob.ExpandedBytes-- },
		"bytes":   func(blob *wire.BaselineBlob) { blob.Bytes++ },
		"digest":  func(blob *wire.BaselineBlob) { blob.Digest = "sha256:" + strings.Repeat("0", 64) },
	} {
		for index := range 5 {
			f := newFixture(t)
			change(&f.product.assessment.Candidates[index].Blob)
			_, err := f.try(t.Context(), wire.BaselineModeAuto)
			requireRefusal(t, err, wire.BaselineObservationManifestInvalid)
			f.requireFiles(t, map[string]string{})
			if t.Failed() {
				t.Fatalf("%s of component %d", name, index)
			}
		}
	}
}

func TestAnAbsentBaselineStartsColdOnlyInAuto(t *testing.T) {
	f := newFixture(t)
	if err := os.RemoveAll(f.layout); err != nil {
		t.Fatal(err)
	}
	if result := f.must(t, wire.BaselineModeAuto); result.receipt != nil || result.plan.Decision != wire.BaselineDecisionCold {
		t.Errorf("auto ended with %+v", result)
	}
	_, err := f.try(t.Context(), wire.BaselineModeRequired)
	requireRefusal(t, err, wire.BaselineObservationNotFound)
	f.requireSettled(t)
}

// A tag names other bytes tomorrow, so a digest pin is the default. A refused tag costs no request.
func TestATagNeedsAPolicyThatTrustsTheRegistry(t *testing.T) {
	f := newFixture(t)
	f.reference = "registry.example/team/baseline:main"
	requests := 0
	f.effects.Transport = refusing(func() { requests++ })
	_, err := f.try(t.Context(), wire.BaselineModeAuto)
	requireRefusal(t, err, wire.BaselineObservationUnpinned)
	if requests != 0 {
		t.Errorf("a refused tag made %d requests", requests)
	}
	f.product.workspace.Settings.Trust = wire.BaselineTrustRegistry
	if result := f.must(t, wire.BaselineModeAuto); result.plan.Observation != wire.BaselineObservationUnreachable || requests == 0 {
		t.Errorf("a trusted tag ended with %+v after %d requests", result.plan, requests)
	}
}

// refusing is a network without a route.
type refusing func()

func (r refusing) RoundTrip(*http.Request) (*http.Response, error) {
	r()
	return nil, errors.New("no route to host")
}

func TestAnIncompatibleComponentIsNotTransferred(t *testing.T) {
	f := newFixture(t)
	for _, kind := range []wire.BaselineComponentKind{wire.BaselineComponentKindGradleTransforms, wire.BaselineComponentKindWorkspaceIndex} {
		f.product.rejections[kind] = wire.NewBaselineRejection(wire.BaselineMismatchGradleHome, "/a", "/b")
		for _, candidate := range f.product.assessment.Candidates {
			if candidate.Blob.Kind == kind {
				digest := strings.TrimPrefix(candidate.Blob.Digest, "sha256:")
				if err := os.Truncate(filepath.Join(f.layout, "blobs", "sha256", digest), 0); err != nil {
					t.Fatal(err)
				}
			}
		}
	}
	_, err := f.try(t.Context(), wire.BaselineModeRequired)
	requireRefusal(t, err, wire.BaselineObservationPartlyCompatible)
	f.requireFiles(t, map[string]string{})
	result := f.must(t, wire.BaselineModeAuto)
	if len(result.receipt.Restored) != 4 || f.product.imports != 0 {
		t.Errorf("the receipt is %+v", result.receipt)
	}
}

func TestOffNeitherReadsNorKeepsABaseline(t *testing.T) {
	f := newFixture(t)
	f.effects.Transport = nil
	if result := f.must(t, wire.BaselineModeOff); result.plan.Decision != wire.BaselineDecisionCold || result.receipt != nil {
		t.Errorf("off ended with %+v", result)
	}
	f.requireFiles(t, map[string]string{})
}

// Off reads no baseline, but it still prints the reference, and a person can paste a credential into that.
func TestOffDoesNotRepeatATextThatIsNoReference(t *testing.T) {
	f := newFixture(t)
	for text, want := range map[string]string{
		"me:SECRET@ghcr.io/a/b":     "",
		"ghcr.io/team/baseline:one": "ghcr.io/team/baseline:one",
	} {
		seen, err := f.observe(t.Context(), request{mode: wire.BaselineModeOff, reference: text}, f.product.workspace)
		if err != nil || string(seen.plan.Reference) != want || seen.plan.Observation != wire.BaselineObservationDisabled {
			t.Errorf("%q gives %+v, %v", text, seen.plan, err)
		}
	}
}

// A receipt answers only while everything that it names is still there.
func TestADeletedComponentIsRestoredAgain(t *testing.T) {
	f := newFixture(t)
	f.must(t, wire.BaselineModeRequired)
	if err := os.RemoveAll(f.product.workspace.GradleHome); err != nil {
		t.Fatal(err)
	}
	f.must(t, wire.BaselineModeRequired)
	f.requireFiles(t, wholeFiles)
}

func TestACancelledTransferLeavesNothing(t *testing.T) {
	f := newFixture(t)
	ctx, cancel := context.WithCancel(t.Context())
	ask := f.effects.Ask
	f.effects.Ask = func(inner context.Context, gradleHome string, arguments ...string) ([]byte, error) {
		if arguments[0] == "assess" {
			defer cancel()
		}
		return ask(inner, gradleHome, arguments...)
	}
	if _, err := f.try(ctx, wire.BaselineModeAuto); !errors.Is(err, context.Canceled) {
		t.Errorf("the error is %v, want the cancellation", err)
	}
	f.requireFiles(t, map[string]string{})
	f.requireSettled(t)
}

func TestAStoreInUseIsBusyAndTheNextRunFinishes(t *testing.T) {
	f := newFixture(t)
	installed := f.product.importing
	f.product.importing = func() wire.BaselineImport {
		return wire.BaselineImport{SchemaVersion: 1, Outcome: wire.BaselineImportOutcomeBusy}
	}
	_, err := f.try(t.Context(), wire.BaselineModeAuto)
	var busy *Rejection
	if !errors.As(err, &busy) || busy.Failure != StoreBusy {
		t.Fatalf("the error is %v, want %s", err, StoreBusy)
	}
	// The second busy run finds the journal of the first. No run may delete the files that the journal names.
	if err := os.RemoveAll(f.layout); err != nil {
		t.Fatal(err)
	}
	if _, err := f.try(t.Context(), wire.BaselineModeAuto); !errors.As(err, &busy) || busy.Failure != StoreBusy {
		t.Fatalf("the second error is %v, want %s", err, StoreBusy)
	}
	f.product.importing = installed
	if result := f.must(t, wire.BaselineModeRequired); len(result.receipt.Restored) != 6 {
		t.Errorf("the receipt is %+v", result.receipt)
	}
	f.requireFiles(t, wholeFiles)
	f.requireSettled(t)
}

func TestTwoRestoresShareOneResult(t *testing.T) {
	f := newFixture(t)
	workspace := f.product.workspace
	results := make(chan error, 2)
	for range 2 {
		go func() {
			_, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference}, workspace)
			results <- err
		}()
	}
	for range 2 {
		if err := <-results; err != nil {
			t.Error(err)
		}
	}
	if f.product.imports != 1 {
		t.Errorf("the index was imported %d times", f.product.imports)
	}
	f.requireFiles(t, wholeFiles)
	f.requireSettled(t)
}

// interrupted is a machine whose restore ended right after its durable journal.
func interrupted(t *testing.T) (*fixture, wire.BaselineJournal) {
	t.Helper()
	f := newFixture(t)
	plant(t, f.product.workspace.Root, map[string]string{"settings.gradle.kts": ""})
	if err := os.MkdirAll(f.store.directory, 0o700); err != nil {
		t.Fatal(err)
	}
	seen, err := f.observe(t.Context(), request{mode: wire.BaselineModeAuto, reference: f.reference}, f.product.workspace)
	if err != nil {
		t.Fatal(err)
	}
	journal, err := f.stage(t.Context(), f.store, seen, f.product.workspace)
	if err == nil {
		err = f.store.write(journalName, journal)
	}
	if err != nil {
		t.Fatal(err)
	}
	return f, journal
}

// Another checkout finishes the work, but the index still belongs to the checkout that asked for it.
func TestAnInterruptedRestoreKeepsItsOwnCheckout(t *testing.T) {
	other := func(f *fixture) wire.BaselineWorkspace {
		workspace := f.product.workspace
		workspace.Root += "-other"
		return workspace
	}

	f, journal := interrupted(t)
	_, seen, err := f.restore(t.Context(), request{mode: wire.BaselineModeOff}, other(f))
	if err != nil {
		t.Fatal(err)
	}
	if !seen.Seedable {
		t.Error("the caller keeps a description from before the index was saved")
	}
	if want := []string{journal.Workspace}; !slices.Equal(f.product.importedFor, want) {
		t.Errorf("the index was imported for %v, want %v", f.product.importedFor, want)
	}
	f.requireFiles(t, wholeFiles)

	// With another Gradle home, this process cannot finish it, and must not discard it without a request.
	f, _ = interrupted(t)
	f.product.workspace.Machine = "another Gradle home"
	var busy *Rejection
	if _, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeAuto}, other(f)); !errors.As(err, &busy) ||
		busy.Failure != StoreBusy || !strings.Contains(busy.Detail, journal.Workspace[len(journal.Workspace)-8:]) {
		t.Errorf("the error is %v, want %s with the checkout", err, StoreBusy)
	}
	if _, found, _ := f.store.journal(); !found {
		t.Error("the interrupted restore of another checkout was discarded")
	}
	if _, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeOff}, other(f)); err != nil {
		t.Error(err)
	}
	f.requireFiles(t, map[string]string{})
	f.requireSettled(t)

	// After an upgrade, its own checkout starts again.
	f, _ = interrupted(t)
	f.product.workspace.Machine = "a later Kast"
	f.must(t, wire.BaselineModeRequired)
	f.requireFiles(t, wholeFiles)
}

// A rename cannot cross file systems. The commit must find that before its journal exists.
func TestAGradleCacheOnAnotherFileSystemIsRefusedBeforeTheCommit(t *testing.T) {
	elsewhere, err := os.MkdirTemp("/dev/shm", "kast-baseline-test-")
	if err != nil {
		t.Skip("this system has no second file system for the test")
	}
	t.Cleanup(func() { _ = os.RemoveAll(elsewhere) })
	f := newFixture(t)
	home := f.product.workspace.GradleHome
	if err := errors.Join(os.MkdirAll(home, 0o700), os.Symlink(elsewhere, filepath.Join(home, "caches"))); err != nil {
		t.Fatal(err)
	}
	_, err = f.try(t.Context(), wire.BaselineModeAuto)
	requireRefusal(t, err, wire.BaselineObservationStorageUnavailable)
	f.requireSettled(t)
}

func TestAFileInTheWayIsFoundBeforeTheCommit(t *testing.T) {
	f := newFixture(t)
	plant(t, f.product.workspace.GradleHome, map[string]string{"wrapper": "a file"})
	_, err := f.try(t.Context(), wire.BaselineModeAuto)
	requireRefusal(t, err, wire.BaselineObservationStorageUnavailable)
	f.requireFiles(t, map[string]string{"wrapper": "a file"})
	f.requireSettled(t)
}

// The checkout that started a restore can be damaged later. A caller without a baseline is not blocked by it.
func TestOffRemovesTheRestoreOfAnUnreadableCheckout(t *testing.T) {
	f, journal := interrupted(t)
	other := f.product.workspace
	other.Root += "-other"
	f.directory = other.Root
	ask := f.effects.Ask
	f.effects.Ask = func(ctx context.Context, gradleHome string, arguments ...string) ([]byte, error) {
		if arguments[0] == "describe" && arguments[1] == journal.Workspace {
			return nil, errors.New("invalid kast-baseline.json")
		}
		return ask(ctx, gradleHome, arguments...)
	}
	if _, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeAuto}, other); err == nil {
		t.Error("auto discarded the restore of another checkout")
	}
	if _, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeOff}, other); err != nil {
		t.Error(err)
	}
	f.requireFiles(t, map[string]string{})
	f.requireSettled(t)
}

// Each file that Kast or Gradle reads appears only while a durable journal can explain it.
func TestTheJournalExistsFromBeforeTheFirstVisibleChangeUntilTheReceipt(t *testing.T) {
	f := newFixture(t)
	installed := f.product.importing
	f.product.importing = func() wire.BaselineImport {
		if _, found, err := f.store.journal(); !found || err != nil {
			t.Errorf("the index was imported without a journal: %v", err)
		}
		f.requireFiles(t, map[string]string{})
		return installed()
	}
	f.must(t, wire.BaselineModeRequired)

	// A journal that cannot be deleted keeps its staged files.
	f, journal := interrupted(t)
	name := filepath.Join(f.store.directory, journalName)
	if err := errors.Join(os.Remove(name), os.MkdirAll(filepath.Join(name, "held"), 0o700)); err != nil {
		t.Fatal(err)
	}
	if err := f.store.settle(journal.Staging); err == nil {
		t.Error("the commit ended with its journal in place")
	}
	if complete, err := whole(journal); !complete || err != nil {
		t.Errorf("the staged files are gone before the journal: %v", err)
	}
}

func TestAMoveNeverReplacesADirectoryThatAppeared(t *testing.T) {
	_, journal := interrupted(t)
	move := journal.Moves[0]
	if err := os.MkdirAll(move.To, 0o700); err != nil {
		t.Fatal(err)
	}
	if occupied, err := place(move); !occupied || err != nil {
		t.Errorf("an empty directory gives %v, %v", occupied, err)
	}
	if staged, err := exists(move.From); !staged || err != nil {
		t.Errorf("the staged component is gone: %v", err)
	}
}

func TestAReceiptAnswersOnlyForItsMachineAndWithAnIndex(t *testing.T) {
	f := newFixture(t)
	f.must(t, wire.BaselineModeRequired)
	r := request{mode: wire.BaselineModeAuto, reference: f.reference}
	for name, test := range map[string]struct {
		change func(*wire.BaselineWorkspace)
		found  bool
	}{
		"the same machine":        {func(*wire.BaselineWorkspace) {}, true},
		"another machine":         {func(w *wire.BaselineWorkspace) { w.Machine = "other" }, false},
		"no index any more":       {func(w *wire.BaselineWorkspace) { w.Seedable = false }, false},
		"a workspace that exists": {func(w *wire.BaselineWorkspace) { w.Seedable, w.Prepared = false, true }, true},
	} {
		workspace := f.product.workspace
		test.change(&workspace)
		if _, found, err := reuse(f.store, r, workspace); found != test.found || err != nil {
			t.Errorf("%s: the receipt answers %v, %v", name, found, err)
		}
	}
}

func TestTheRepositoryCannotChooseAMutableDirectory(t *testing.T) {
	f := newFixture(t)
	directory, _, _ := strings.Cut(f.reference, "@")
	_, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeAuto, reference: directory, fromPolicy: true}, f.product.workspace)
	requireRefusal(t, err, wire.BaselineObservationUnpinned)
	if _, _, err := f.restore(t.Context(), request{mode: wire.BaselineModeAuto, reference: directory}, f.product.workspace); err != nil {
		t.Error(err)
	}
}
