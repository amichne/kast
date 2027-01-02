package baseline

import (
	"bytes"
	"context"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/amichne/kast/frontend/internal/wire"
)

func TestOnlyTheNamedRegistryReceivesTheToken(t *testing.T) {
	credential, err := Registry{"ghcr.io", "me", "secret"}.credential()
	if err != nil {
		t.Fatal(err)
	}
	if user, secret, ok := credential("GHCR.io"); !ok || user != "me" || secret != "secret" {
		t.Errorf("ghcr.io receives %q, %q, %v", user, secret, ok)
	}
	for _, host := range []string{"evil.example", "ghcr.io.evil.example", "ghcr.io:8443", ""} {
		if _, secret, ok := credential(host); ok || secret != "" {
			t.Errorf("%q receives the token", host)
		}
	}
	var usage *Rejection
	if _, err := (Registry{token: "secret"}).credential(); !errors.As(err, &usage) || usage.Failure != UsageRejected ||
		strings.Contains(usage.Error()+usage.Next, "secret") {
		t.Errorf("a token without a host gives %v", err)
	}
	if credential, err := (Registry{}).credential(); err != nil {
		t.Error(err)
	} else if _, _, ok := credential("ghcr.io"); ok {
		t.Error("no token became a credential")
	}
}

func TestTheRegistryAccessLeavesTheEnvironmentAndNoMessageShowsIt(t *testing.T) {
	environment := []string{"A=1", wire.VariableBaselineHost + "=ghcr.io", wire.VariableBaselineUser + "=me",
		wire.VariableBaselineToken + "=a=b", wire.VariableBaseline + "=x", wire.VariableBaselineMode + "=auto",
		wire.VariableBaselineToken + "_FILE=/f"}
	registry, rest := TakeRegistry(environment)
	if want := (Registry{"ghcr.io", "me", "a=b"}); registry != want {
		t.Error("the access is not that of the environment")
	}
	if want := []string{"A=1", environment[4], environment[5], environment[6]}; !slices.Equal(rest, want) {
		t.Errorf("a child receives %v, want %v", rest, want)
	}
	for _, format := range []string{"%v", "%+v", "%#v", "%s"} {
		if text := fmt.Sprintf(format, registry); text != "registry access" {
			t.Errorf("%s shows %s", format, text)
		}
	}
	for _, variable := range environment[1:4] {
		name, value, _ := strings.Cut(variable, "=")
		t.Setenv(name, value)
	}
	if err := ForgetRegistry(os.Unsetenv); err != nil {
		t.Fatal(err)
	}
	if left, _ := TakeRegistry(os.Environ()); left != (Registry{}) {
		t.Error("this process still holds the access")
	}
}

// ready answers the public commands and the wrapper of a machine whose Host starts from the imported index.
func ready(f *fixture, ran *[]string) {
	f.effects.Kast = func(_ context.Context, variables []string, _ io.Writer, arguments ...string) (int, error) {
		*ran = append(*ran, strings.Join(append(variables, arguments...), " "))
		if arguments[0] == "workspace" {
			f.product.workspace.Prepared = true
			f.product.workspace.SeededFrom = "donor"
		}
		return 0, nil
	}
	f.effects.Run = func(_ context.Context, _ string, _ []string, _ io.Writer, command ...string) (int, error) {
		*ran = append(*ran, strings.Join(append([]string{filepath.Base(command[0])}, command[1:]...), " "))
		return 0, nil
	}
}

func TestAPreparationRestoresGeneratesAndWaitsInThisOrder(t *testing.T) {
	f := newFixture(t)
	f.product.workspace.Settings.Generate = []string{"kspKotlin"}
	f.product.workspace.Settings.HostHeapMib = 4096
	var ran []string
	ready(f, &ran)
	result, err := f.prepare(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference})
	if err != nil {
		t.Fatal(err)
	}
	if result.Index != wire.BaselineIndexUseUsed {
		t.Errorf("the index is %s", result.Index)
	}
	root := f.product.workspace.Root
	if want := []string{"gradlew --console=plain kspKotlin",
		"config set KAST_HOST_MAX_HEAP_MIB 4096 --workspace " + root, "workspace wait --workspace " + root}; !slices.Equal(ran, want) {
		t.Errorf("ran %q, want %q", ran, want)
	}

	// An edit can make generated sources old, so a resume makes them again.
	ran = nil
	if _, err := f.prepare(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference}); err != nil {
		t.Fatal(err)
	}
	if !slices.Contains(ran, "gradlew --console=plain kspKotlin") || f.product.imports != 1 {
		t.Errorf("the resume ran %q and imported %d times", ran, f.product.imports)
	}
}

// Any other step can use the network, so it could supply what the baseline lacks before the offline build.
func TestVerifyBuildsOfflineBeforeAnyOtherStep(t *testing.T) {
	f := newFixture(t)
	f.product.workspace.Settings.Generate = []string{"kspKotlin"}
	f.product.workspace.Settings.Prepare = []string{"testClasses"}
	var ran []string
	ready(f, &ran)
	run := f.effects.Run
	f.effects.Run = func(ctx context.Context, directory string, variables []string, out io.Writer, command ...string) (int, error) {
		if len(ran) == 0 {
			f.requireFiles(t, wholeFiles)
		}
		return run(ctx, directory, variables, out, command...)
	}
	if err := f.verify(t.Context(), options{from: f.reference}); err != nil {
		t.Fatal(err)
	}
	if want := "gradlew --console=plain --offline kspKotlin testClasses"; ran[0] != want {
		t.Errorf("verify started with %q, want %q", ran[0], want)
	}
	if err := f.verify(t.Context(), options{from: f.reference}); err == nil {
		t.Error("verify accepts a machine with an earlier restore")
	}
}

// gitCheckout gives the fixture a repository with one commit and the real Git. Its build writes the files of left.
func gitCheckout(t *testing.T, f *fixture, left ...string) {
	t.Helper()
	root := f.product.workspace.Root
	run := f.effects.Run
	f.effects.Run = func(ctx context.Context, directory string, variables []string, out io.Writer, command ...string) (int, error) {
		if command[0] != "git" {
			for _, file := range left {
				plant(t, root, map[string]string{file: "left by the build"})
			}
			return run(ctx, directory, variables, out, command...)
		}
		git := exec.CommandContext(ctx, "git", command[1:]...)
		git.Dir, git.Stdout, git.Stderr = directory, out, out
		err := git.Run()
		return git.ProcessState.ExitCode(), err
	}
	plant(t, root, map[string]string{".gitignore": "build/\n.gradle/\n*.cache\n", "settings.gradle.kts": "",
		"app/build.gradle.kts": "", policyName: "{}"})
	for _, arguments := range [][]string{{"init", "--quiet"}, {"add", "."}, {"-c", "user.name=t", "-c", "user.email=t@example.com",
		"-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + t.TempDir(), "commit", "--quiet", "-m", "first"}} {
		if _, err := f.git(t.Context(), root, arguments...); err != nil {
			t.Fatal(err)
		}
	}
}

// commitAll makes root a repository, if it is none, and commits each file there.
func commitAll(t *testing.T, f *fixture, root string) {
	t.Helper()
	for _, arguments := range [][]string{{"init", "--quiet"}, {"add", "."}, {"-c", "user.name=t", "-c", "user.email=t@example.com",
		"-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + t.TempDir(), "commit", "--quiet", "-m", "next"}} {
		if _, err := f.git(t.Context(), root, arguments...); err != nil {
			t.Fatal(err)
		}
	}
}

// withSubmodules gives the checkout of the fixture the submodule "lib", which holds the submodule "data". A third one,
// "docs", is not checked out. No .gitmodules names "vendored", which is a repository that someone added by mistake.
func withSubmodules(t *testing.T, f *fixture) {
	t.Helper()
	gitCheckout(t, f)
	add := func(root, name, from string) {
		if _, err := f.git(t.Context(), root, "-c", "protocol.file.allow=always", "submodule", "--quiet", "add", from, name); err != nil {
			t.Fatal(err)
		}
	}
	data, lib, root := t.TempDir(), t.TempDir(), f.product.workspace.Root
	plant(t, data, map[string]string{"data.yaml": "a: 1"})
	commitAll(t, f, data)
	plant(t, lib, map[string]string{"lib.txt": "lib"})
	commitAll(t, f, lib)
	add(lib, "data", data)
	commitAll(t, f, lib)
	add(root, "lib", lib)
	add(root, "docs", data)
	vendored := filepath.Join(root, "vendored")
	if err := os.Mkdir(vendored, 0o755); err != nil {
		t.Fatal(err)
	}
	plant(t, vendored, map[string]string{"own.txt": "own"})
	commitAll(t, f, vendored)
	commitAll(t, f, root)
	// Without a .gitmodules entry, `git submodule` stops at once. So the rest names each submodule.
	for _, arguments := range [][]string{
		{"-c", "protocol.file.allow=always", "submodule", "--quiet", "update", "--init", "--recursive", "lib"},
		{"submodule", "--quiet", "deinit", "--force", "docs"},
		{"config", "submodule.lib.ignore", "all"},
	} {
		if _, err := f.git(t.Context(), root, arguments...); err != nil {
			t.Fatal(err)
		}
	}
}

func TestVerifyGivesTheNewWorktreeTheSubmodulesOfTheCheckout(t *testing.T) {
	f := newFixture(t)
	ready(f, &[]string{})
	withSubmodules(t, f)
	kast := f.effects.Kast
	var opened []string
	f.effects.Kast = func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error) {
		if arguments[0] == "workspace" {
			root := arguments[len(arguments)-1]
			opened = append(opened, root)
			for _, file := range []string{"lib/lib.txt", "lib/data/data.yaml", "vendored/own.txt"} {
				if _, err := os.Stat(filepath.Join(root, file)); err != nil {
					t.Error(err)
				}
			}
			if changed, err := f.git(ctx, root, "status", "--porcelain", "--ignore-submodules=none"); err != nil || changed != "" {
				t.Errorf("%s has the changes %q (%v)", root, changed, err)
			}
			if entries, err := os.ReadDir(filepath.Join(root, "docs")); err != nil || len(entries) != 0 {
				t.Errorf("docs in %s holds %v (%v)", root, entries, err)
			}
		}
		return kast(ctx, variables, out, arguments...)
	}
	if err := f.verify(t.Context(), options{from: f.reference}); err != nil {
		t.Fatal(err)
	}
	if len(opened) != 2 {
		t.Errorf("verify opened %q", opened)
	}
}

func TestProduceRefusesAChangedSubmoduleThatGitIgnores(t *testing.T) {
	f := newFixture(t)
	ready(f, &[]string{})
	withSubmodules(t, f)
	root := f.product.workspace.Root
	if _, err := f.git(t.Context(), root, "remote", "add", "origin", "https://example.com/project"); err != nil {
		t.Fatal(err)
	}
	plant(t, root, map[string]string{"lib/build/left.txt": "left by a build"})
	if _, err := f.sourceOf(t.Context(), root); err != nil {
		t.Errorf("an untracked file and an absent submodule stop the baseline: %v", err)
	}
	plant(t, root, map[string]string{"lib/data/data.yaml": "a: 2"})
	var rejected *Rejection
	if _, err := f.sourceOf(t.Context(), root); !errors.As(err, &rejected) || rejected.Failure != SourceUnfit ||
		!strings.Contains(rejected.Detail, "lib") {
		t.Errorf("the error is %v, want %s with the submodule", err, SourceUnfit)
	}
}

// Git reads the ignore setting of an inner submodule from the configuration of the submodule around it.
func TestProduceRefusesAnInnerSubmoduleThatItsParentIgnores(t *testing.T) {
	f := newFixture(t)
	ready(f, &[]string{})
	withSubmodules(t, f)
	root := f.product.workspace.Root
	for directory, arguments := range map[string][]string{
		root:                       {"remote", "add", "origin", "https://example.com/project"},
		filepath.Join(root, "lib"): {"config", "submodule.data.ignore", "all"},
	} {
		if _, err := f.git(t.Context(), directory, arguments...); err != nil {
			t.Fatal(err)
		}
	}
	plant(t, root, map[string]string{"lib/data/left.txt": "left by a build"})
	if _, err := f.sourceOf(t.Context(), root); err != nil {
		t.Errorf("an untracked file of an inner submodule stops the baseline: %v", err)
	}
	plant(t, root, map[string]string{"lib/data/data.yaml": "a: 2"})
	var rejected *Rejection
	if _, err := f.sourceOf(t.Context(), root); !errors.As(err, &rejected) || rejected.Failure != SourceUnfit ||
		!strings.Contains(rejected.Detail, "lib/data") {
		t.Errorf("the error is %v, want %s with the inner submodule", err, SourceUnfit)
	}
}

func TestVerifyNamesTheLeftoversBelowTheTopOfTheCheckout(t *testing.T) {
	f := newFixture(t)
	f.product.workspace.Settings.Prepare = []string{"classes"}
	f.product.workspace.Settings.GradleModel = true
	f.product.modelReuse = []wire.ManagedImportReuse{wire.ManagedImportReuseArchivedCheckoutDiffers}
	ready(f, &[]string{})
	gitCheckout(t, f, "app/left.cache", "other/left.txt")
	top := f.product.workspace.Root
	f.product.workspace.Root = filepath.Join(top, "app")
	f.directory = f.product.workspace.Root
	err := f.verify(t.Context(), options{from: f.reference})
	if want := "in " + top + " differ from the commit after the offline build:\n  other/\n  app/left.cache"; err == nil ||
		!strings.Contains(err.Error(), want) {
		t.Errorf("the error is %v, want %q", err, want)
	}
}

// A user has a clone in which no build ran, so the model must be current there.
func TestVerifyOpensANewWorktreeBeforeTheCheckoutOfTheBuild(t *testing.T) {
	f := newFixture(t)
	var ran []string
	ready(f, &ran)
	if err := f.verify(t.Context(), options{from: f.reference}); err != nil {
		t.Fatal(err)
	}
	var opened []string
	for _, command := range ran {
		if root, ok := strings.CutPrefix(command, "workspace wait --workspace "); ok {
			opened = append(opened, root)
		}
	}
	if len(opened) != 2 || opened[0] == f.product.workspace.Root || opened[1] != f.product.workspace.Root {
		t.Errorf("verify opened %q", opened)
	}
}

func TestVerifyNamesWhatTheBuildLeftWhenANewCheckoutImportsAgain(t *testing.T) {
	const used, differs = wire.ManagedImportReuseCurrent, wire.ManagedImportReuseArchivedCheckoutDiffers
	output := []string{"build/a.jar", "app/build/b.jar"}
	for name, test := range map[string]struct {
		asked     bool
		decisions []wire.ManagedImportReuse
		left      []string
		failure   Failure
		names     string
	}{
		"the model is used":                  {true, []wire.ManagedImportReuse{used}, append(output, "tools/a.cache"), "", ""},
		"an ignored file":                    {true, []wire.ManagedImportReuse{differs, used}, append(output, "tools/a.cache"), ModelNotUsed, "\n  tools/"},
		"a file that is not ignored":         {true, []wire.ManagedImportReuse{differs, used}, append(output, "new.txt"), ModelNotUsed, "\n  new.txt"},
		"a changed file":                     {true, []wire.ManagedImportReuse{differs, used}, []string{"settings.gradle.kts"}, ModelNotUsed, "\n  settings.gradle.kts"},
		"a source file":                      {true, []wire.ManagedImportReuse{differs}, []string{"app/A.kt"}, ModelNotUsed, "\n  app/A.kt"},
		"a later decision":                   {true, []wire.ManagedImportReuse{used, wire.ManagedImportReuseDirty}, nil, ModelNotUsed, "DIRTY"},
		"absent generated sources":           {true, []wire.ManagedImportReuse{wire.ManagedImportReuseGeneratedSourcesAbsent}, nil, ModelNotUsed, "GENERATED"},
		"a file that the import also writes": {true, []wire.ManagedImportReuse{differs}, []string{"again.cache"}, ModelNotUsed, "\n  again.cache"},
		"names that never count":             {true, []wire.ManagedImportReuse{differs}, []string{"app/__pycache__/a.pyc"}, ModelNotUsed, "left no path"},
		"only build output":                  {true, []wire.ManagedImportReuse{differs, used}, append(output, policyName), ModelNotUsed, "left no path"},
		"a policy without a commit":          {true, []wire.ManagedImportReuse{differs, used}, []string{"app/" + policyName}, ModelNotUsed, "\n  app/"},
		"another reason":                     {true, []wire.ManagedImportReuse{wire.ManagedImportReuseNoImportedModel}, nil, ModelNotUsed, "NO_IMPORTED_MODEL"},
		"no decision":                        {true, nil, nil, EvidenceMissing, "no decision"},
		"a policy without a model":           {false, []wire.ManagedImportReuse{wire.ManagedImportReuseNoImportedModel}, nil, "", ""},
	} {
		t.Run(name, func(t *testing.T) {
			f := newFixture(t)
			f.product.workspace.Settings.Prepare = []string{"classes"}
			f.product.workspace.Settings.GradleModel = test.asked
			f.product.modelReuse = test.decisions
			ready(f, &[]string{})
			gitCheckout(t, f, test.left...)
			kast := f.effects.Kast
			f.effects.Kast = func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error) {
				if arguments[0] == "workspace" {
					// The import also runs the scripts of the build, after the comparison.
					plant(t, arguments[len(arguments)-1], map[string]string{"again.cache": "left by the import"})
				}
				return kast(ctx, variables, out, arguments...)
			}
			err := f.verify(t.Context(), options{from: f.reference})
			var rejected *Rejection
			if test.failure == "" {
				if err != nil {
					t.Error(err)
				}
			} else if !errors.As(err, &rejected) || rejected.Failure != test.failure || !strings.Contains(rejected.Detail, test.names) ||
				strings.Contains(rejected.Detail, "build/") {
				t.Errorf("the error is %v, want %s with %q", err, test.failure, test.names)
			}
		})
	}
}

func TestVerifyOpensTheGradleRootOfTheSecondWorktree(t *testing.T) {
	for nested, top := range map[string]string{"": "", "builds/app/": "../.."} {
		f := newFixture(t)
		var ran []string
		ready(f, &ran)
		run := f.effects.Run
		f.effects.Run = func(ctx context.Context, directory string, variables []string, out io.Writer, command ...string) (int, error) {
			if slices.Contains(command, "--show-prefix") {
				fmt.Fprintln(out, nested)
			}
			return run(ctx, directory, variables, out, command...)
		}
		root := f.product.workspace.Root
		if nested != "" {
			root = filepath.Join(root, nested)
			if err := os.MkdirAll(root, 0o755); err != nil {
				t.Fatal(err)
			}
			f.product.workspace.Root = root
		}
		if err := f.verify(t.Context(), options{from: f.reference}); err != nil {
			t.Fatal(err)
		}
		var checkout, stopped string
		for _, command := range ran {
			if rest, ok := strings.CutPrefix(command, "git worktree add --detach "); ok {
				checkout = strings.TrimSuffix(rest, " HEAD")
			}
			if rest, ok := strings.CutPrefix(command, "stop --workspace "); ok && stopped == "" {
				stopped = rest
			}
		}
		if stopped != filepath.Join(checkout, nested) || filepath.Base(checkout) != filepath.Base(filepath.Join(root, top)) {
			t.Errorf("with the prefix %q, the worktree is %q and its workspace %q", nested, checkout, stopped)
		}
	}
}

func TestVerifyTakesTheReferenceOfThePolicy(t *testing.T) {
	f := newFixture(t)
	f.product.workspace.Settings.Baseline = f.reference
	var ran []string
	ready(f, &ran)
	if err := f.verify(t.Context(), options{}); err != nil {
		t.Fatal(err)
	}
	f.requireFiles(t, wholeFiles)
}

func TestAWorkspaceWithoutTheRestoredIndexIsNamed(t *testing.T) {
	f := newFixture(t)
	var ran []string
	ready(f, &ran)
	kast := f.effects.Kast
	f.effects.Kast = func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error) {
		status, err := kast(ctx, variables, out, arguments...)
		f.product.workspace.SeededFrom = "another donor"
		return status, err
	}
	_, err := f.prepare(t.Context(), request{mode: wire.BaselineModeRequired, reference: f.reference})
	var unused *Rejection
	if !errors.As(err, &unused) || unused.Failure != IndexNotUsed {
		t.Errorf("the error is %v, want %s", err, IndexNotUsed)
	}
}

func TestAPreparationNamesTheJavaOfTheGradleImport(t *testing.T) {
	f := newFixture(t)
	var ran []string
	ready(f, &ran)
	f.product.workspace.JavaHome = "/store/runtimes/build/jbr"
	kast := f.effects.Kast
	// The first Host publishes the shared copy of its Java, and its Gradle import runs on that copy.
	f.effects.Kast = func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error) {
		if arguments[0] == "workspace" {
			f.product.workspace.JavaHome = "/store/shared/jdks/content"
		}
		return kast(ctx, variables, out, arguments...)
	}
	var out bytes.Buffer
	f.out, f.json = &out, true
	if err := f.showPreparation(t.Context(), options{mode: "required", from: f.reference}); err != nil {
		t.Fatal(err)
	}
	var result wire.BaselinePreparation
	if err := json.Unmarshal(out.Bytes(), &result); err != nil {
		t.Fatal(err)
	}
	if result.JavaHome != "/store/shared/jdks/content" || result.GradleHome != f.product.workspace.GradleHome {
		t.Errorf("the document names Java %q and Gradle home %q", result.JavaHome, result.GradleHome)
	}
	if !strings.Contains(out.String(), `"javaHome": "/store/shared/jdks/content"`) {
		t.Errorf("the document is %s", out.String())
	}
}

func TestARefusalHasADocumentWithEveryReason(t *testing.T) {
	f := newFixture(t)
	f.product.rejections[wire.BaselineComponentKindWorkspaceIndex] =
		wire.NewBaselineRejection(wire.BaselineMismatchStoreRoot, "/root/store", "/home/ubuntu/store")
	var out bytes.Buffer
	f.out, f.json = &out, true
	err := f.showPreparation(t.Context(), options{mode: "required", from: f.reference})
	requireRefusal(t, err, wire.BaselineObservationPartlyCompatible)
	var result wire.BaselinePreparation
	if err := json.Unmarshal(out.Bytes(), &result); err != nil {
		t.Fatal(err)
	}
	if last := result.Plan.Candidates[len(result.Plan.Candidates)-1]; result.Plan.Decision != wire.BaselineDecisionRefuse ||
		last.Rejections[0].Reason != wire.BaselineMismatchStoreRoot {
		t.Errorf("the document is %+v", result)
	}
	if !strings.Contains(f.log.String(), "STORE_ROOT: the baseline has /root/store; here is /home/ubuntu/store") {
		t.Errorf("the text form is\n%s", f.log)
	}
}

// Kast refuses a store that others can enter, and a build comes before the first workspace.
func TestABuildCreatesAPrivateGradleHome(t *testing.T) {
	f := newFixture(t)
	var ran []string
	ready(f, &ran)
	if err := f.gradle(t.Context(), f.product.workspace, []string{"classes"}); err != nil {
		t.Fatal(err)
	}
	for home := f.product.workspace.GradleHome; home != filepath.Dir(f.product.workspace.StoreRoot); home = filepath.Dir(home) {
		if info, err := os.Stat(home); err != nil || info.Mode().Perm() != 0o700 {
			t.Errorf("%s has the mode %v (%v)", home, info.Mode(), err)
		}
	}
}

func TestProduceFindsAWrongReadinessFileBeforeTheBuild(t *testing.T) {
	f := newFixture(t)
	f.product.workspace.Settings.Readiness = wire.NewBaselineReadiness("A", "src/A.kt")
	var ran []string
	ready(f, &ran)
	err := f.produce(t.Context(), options{output: filepath.Join(t.TempDir(), "layout")})
	var missing *Rejection
	if !errors.As(err, &missing) || missing.Failure != EvidenceMissing || !strings.Contains(missing.Detail, "src/A.kt") {
		t.Errorf("the error is %v, want %s with the file", err, EvidenceMissing)
	}
	if slices.ContainsFunc(ran, func(command string) bool { return !strings.HasPrefix(command, "git ") }) {
		t.Errorf("ran %q before the refusal", ran)
	}
}

// The model names repository addresses, so only the policy of the repository puts it into a baseline.
func TestProduceExportsTheGradleModelOnlyWhenThePolicyAsks(t *testing.T) {
	for _, wanted := range []bool{false, true} {
		f := newFixture(t)
		f.product.workspace.Settings.GradleModel = wanted
		var ran []string
		ready(f, &ran)
		run := f.effects.Run
		f.effects.Run = func(ctx context.Context, directory string, variables []string, out io.Writer, command ...string) (int, error) {
			if slices.Contains(command, "rev-parse") || slices.Contains(command, "get-url") {
				fmt.Fprintln(out, "https://example.com/project")
			}
			return run(ctx, directory, variables, out, command...)
		}
		_ = f.produce(t.Context(), options{output: filepath.Join(t.TempDir(), "layout")})
		position := slices.IndexFunc(ran, func(command string) bool { return strings.HasPrefix(command, "index export ") })
		if position < 0 || strings.Contains(ran[position], " --include-project") != wanted {
			t.Errorf("with the setting %v, produce ran %q", wanted, ran)
		}
		// The index must record the times that the layers give, and for the same directories.
		var timed []string
		for _, kind := range gradleComponents {
			if selected, err := selection(kind, f.product.workspace.GradleVersion); err != nil {
				t.Fatal(err)
			} else if selected.TimedByContent() {
				timed = append(timed, "--content-times "+selected.Root())
			}
		}
		if position < 0 || len(timed) != 3 || !strings.HasSuffix(ran[position], " "+strings.Join(timed, " ")) {
			t.Errorf("produce ran %q, want the directories %q", ran, timed)
		}
	}
}

func TestProduceRefusesAKotlinNativeBuildBeforeTheExport(t *testing.T) {
	f := newFixture(t)
	f.product.obstacles = []wire.BaselineObstacle{wire.BaselineObstacleKotlinNative}
	var ran []string
	ready(f, &ran)
	run := f.effects.Run
	f.effects.Run = func(ctx context.Context, directory string, variables []string, out io.Writer, command ...string) (int, error) {
		if slices.Contains(command, "rev-parse") || slices.Contains(command, "get-url") {
			fmt.Fprintln(out, "https://example.com/project")
		}
		return run(ctx, directory, variables, out, command...)
	}
	err := f.produce(t.Context(), options{output: filepath.Join(t.TempDir(), "layout")})
	var refused *Rejection
	if !errors.As(err, &refused) || refused.Failure != SourceUnfit || !strings.Contains(refused.Detail, "Kotlin/Native") {
		t.Errorf("a build with a native target gives %v", err)
	}
	if slices.ContainsFunc(ran, func(command string) bool { return strings.HasPrefix(command, "index export ") }) {
		t.Errorf("produce exported the index of a build that it refuses: %q", ran)
	}
}

func TestVerifyAcceptsOnlyCompleteEvidence(t *testing.T) {
	good := wire.BaselineIndexing{SchemaVersion: 1, Scans: 2, Library: wire.BaselineScan{Providers: 1, Scanned: 9},
		Jdk: wire.BaselineScan{Providers: 1, Scanned: 9}}
	if defect := unproven(good); defect != "" {
		t.Errorf("complete evidence is refused: %s", defect)
	}
	for name, change := range map[string]func(*wire.BaselineIndexing){
		"no scan":               func(e *wire.BaselineIndexing) { e.Scans = 0 },
		"an unread record":      func(e *wire.BaselineIndexing) { e.Unread = 1 },
		"no library":            func(e *wire.BaselineIndexing) { e.Library.Scanned = 0 },
		"no JDK":                func(e *wire.BaselineIndexing) { e.Jdk.Scanned = 0 },
		"a queued library file": func(e *wire.BaselineIndexing) { e.Library.Queued = 1 },
		"an unknown provider":   func(e *wire.BaselineIndexing) { e.Unknown = []string{"Synthetic library y"} },
	} {
		evidence := good
		if change(&evidence); unproven(evidence) == "" {
			t.Errorf("%s is accepted", name)
		}
	}
}

func TestVerifyNeedsAMachineWithoutAnotherIndex(t *testing.T) {
	f := newFixture(t)
	if err := unused(f.store, f.product.workspace); err != nil {
		t.Errorf("a new machine is refused: %v", err)
	}
	f.must(t, wire.BaselineModeRequired)
	f.product.workspace.Seedable = false
	if err := unused(f.store, f.product.workspace); err == nil {
		t.Error("an earlier restore is accepted")
	}
	workspace := newFixture(t).product.workspace
	workspace.Seedable = true
	if err := unused(newFixture(t).store, workspace); err == nil {
		t.Error("a saved index is accepted")
	}
}

func TestARemoteLosesItsCredential(t *testing.T) {
	for remote, want := range map[string]string{
		"https://user:secret@github.com/a/b?token=x": "https://github.com/a/b",
		"https://github.com/a/b.git":                 "https://github.com/a/b.git",
		"git@github.com:a/b.git":                     "github.com:a/b.git",
		"/srv/git/a":                                 "/srv/git/a",
	} {
		if got := withoutCredential(remote); got != want {
			t.Errorf("%s becomes %s, want %s", remote, got, want)
		}
	}
}

func TestAReferenceWithoutItsOptionIsNotRepeated(t *testing.T) {
	_, err := parse(actions[0], []string{"person:secret@ghcr.io/kast:latest"})
	var refusal *Rejection
	if !errors.As(err, &refusal) || refusal.Failure != UsageRejected || strings.Contains(err.Error(), "secret") {
		t.Errorf("the error is %v", err)
	}
}

// `prepare` refuses a directory without a digest that a policy names, so `init` must not write such a policy.
func TestReplaceIsAFlagThatNeedsABaseline(t *testing.T) {
	for _, a := range []action{prepareAction, actions[1]} {
		parsed, err := parse(a, []string{"--replace", "--json"})
		if err != nil || !parsed.replace || !parsed.json {
			t.Errorf("%s admits %+v, %v", a.name, parsed, err)
		}
		if _, err := parse(a, []string{"--replace=yes"}); err == nil {
			t.Errorf("%s admits a value for --replace", a.name)
		}
	}
	i := &invocation{environment: map[string]string{wire.VariableBaselineMode: "off"}}
	var rejection *Rejection
	if _, err := i.request(options{replace: true}); !errors.As(err, &rejection) || rejection.Failure != UsageRejected {
		t.Errorf("a replacement without a baseline gives %v", err)
	}
	// Nothing in the environment starts a change.
	if r, err := (&invocation{environment: map[string]string{}}).request(options{}); err != nil || r.replace {
		t.Errorf("a plain request is %+v, %v", r, err)
	}
}

func TestInitRefusesAReferenceThatThePolicyCannotUse(t *testing.T) {
	f := newFixture(t)
	plant(t, f.product.workspace.Root, map[string]string{"settings.gradle.kts": ""})
	err := f.initialize(t.Context(), options{from: "oci:/baselines/kast"})
	requireRefusal(t, err, wire.BaselineObservationUnpinned)
	if _, err := os.Stat(filepath.Join(f.product.workspace.Root, policyName)); !errors.Is(err, os.ErrNotExist) {
		t.Errorf("a policy exists: %v", err)
	}
}

func TestInitWritesTheSmallestPolicyOnce(t *testing.T) {
	f := newFixture(t)
	plant(t, f.product.workspace.Root, map[string]string{"settings.gradle.kts": ""})
	if err := f.initialize(t.Context(), options{from: "ghcr.io/team/baseline:main"}); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(f.product.workspace.Root, policyName)
	first, err := os.ReadFile(path)
	var policy wire.BaselinePolicy
	if err = errors.Join(err, json.Unmarshal(first, &policy)); err != nil {
		t.Fatal(err)
	}
	if policy.Baseline == nil || *policy.Trust != wire.BaselineTrustRegistry || policy.Prepare != nil {
		t.Errorf("the policy is %s", first)
	}
	if err := f.initialize(t.Context(), options{}); err == nil {
		t.Error("an existing policy was replaced")
	}
	if again, _ := os.ReadFile(path); !bytes.Equal(first, again) {
		t.Error("an existing policy was changed")
	}
}
