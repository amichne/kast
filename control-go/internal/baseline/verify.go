package baseline

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"

	"github.com/amichne/kast/frontend/internal/wire"
)

// maximumLeftovers bounds a message. The first path is enough to find the task that wrote it.
const maximumLeftovers = 10

// verify proves on this machine that a baseline saves the work that it promises: for a new worktree, and then for this
// checkout, whose index passes through this machine's own storage. The new worktree comes first, because it is what a
// user has after a clone. The offline build leaves files in this checkout, and the model must not need them.
func (i *invocation) verify(ctx context.Context, o options) error {
	workspace, err := i.describe(ctx)
	if err != nil {
		return err
	}
	if err := unused(openStore(workspace.StoreRoot), workspace); err != nil {
		return err
	}
	r := request{mode: wire.BaselineModeRequired, reference: first(o.from, i.environment[wire.VariableBaseline])}.
		under(workspace.Settings)
	if _, _, err := i.restore(ctx, r, workspace); err != nil {
		return err
	}
	// The offline build comes first. An online build or the IDE import can download what the baseline lacks.
	if len(workspace.Settings.Prepare) == 0 {
		i.log("%s names no \"prepare\" task, so no offline build is proven", policyName)
	} else if err := i.gradle(ctx, workspace, slices.Concat([]string{"--offline"}, workspace.Settings.Generate,
		workspace.Settings.Prepare)); err != nil {
		return err
	}
	// The Gradle root can be a directory of the checkout. This prints its path there, and nothing for the top.
	prefix, err := i.git(ctx, workspace.Root, "rev-parse", "--show-prefix")
	if err != nil {
		return err
	}
	parent, err := os.MkdirTemp("", "kast-baseline-verify-")
	if err != nil {
		return unwritable(err)
	}
	defer os.RemoveAll(parent)
	// Gradle names a build after its directory when the build gives no name, so the checkout keeps its name.
	nested := filepath.FromSlash(strings.TrimSuffix(strings.TrimSuffix(prefix, "\n"), "/"))
	top := filepath.Clean(strings.TrimSuffix(workspace.Root, nested))
	checkout := filepath.Join(parent, filepath.Base(top))
	clean := *i
	clean.directory = filepath.Join(checkout, nested)
	if _, err := i.git(ctx, workspace.Root, "worktree", "add", "--detach", checkout, "HEAD"); err != nil {
		return err
	}
	defer func() {
		// The caller's context can be over. The worktree is this command's own.
		ctx := context.WithoutCancel(ctx)
		_ = i.kast(ctx, i.effects.Log, "stop", "--workspace", clean.directory)
		_, _ = i.git(ctx, workspace.Root, "worktree", "remove", "--force", checkout)
	}()
	if err := i.submodules(ctx, top, checkout); err != nil {
		return err
	}
	other, err := clean.describe(ctx)
	if err != nil {
		return err
	}
	evidence, err := clean.opened(ctx, r, other)
	if err != nil {
		return err
	}
	if workspace.Settings.GradleModel {
		if err := i.modelUsed(ctx, evidence, top, checkout); err != nil {
			return err
		}
	}
	if err := i.indexed(other, evidence); err != nil {
		return err
	}
	// One Host at a time, and a stopped Host is what gives its index to a new workspace.
	if err := i.kast(ctx, i.effects.Log, "stop", "--workspace", other.Root); err != nil {
		return err
	}
	if evidence, err = i.opened(ctx, r, workspace); err != nil {
		return err
	}
	return errors.Join(i.indexed(workspace, evidence),
		i.kast(ctx, i.effects.Log, "stop", "--workspace", workspace.Root))
}

// submodules copies each submodule of the checkout at top that is checked out into the new worktree at clean, where Git
// leaves its directory empty. A local clone needs no network and no password. A linked worktree would not do, because a
// Host takes it for another checkout.
func (i *invocation) submodules(ctx context.Context, top, clean string) error {
	held, err := i.held(ctx, top, "")
	if err != nil {
		return err
	}
	for _, one := range held {
		if !one.present {
			continue
		}
		from, to := filepath.Join(top, one.path), filepath.Join(clean, one.path)
		// Each option overrides a setting of the user that stops the copy of a shallow or of an outer submodule.
		if _, err := i.git(ctx, top, "-c", "clone.rejectShallow=false", "clone", "--quiet", "--shared", "--no-checkout",
			from, to); err != nil {
			return err
		}
		if _, err := i.git(ctx, to, "-c", "submodule.recurse=false", "checkout", "--quiet", "--detach", one.revision); err != nil {
			return err
		}
	}
	return nil
}

// submodule is an entry of a Git index that holds a commit and no file. Its path starts at the top of the checkout.
type submodule struct {
	path, revision string
	present        bool
}

// held lists the submodules of the repository at path below top, and after each one that is checked out those inside
// it. It reads the index, because `git submodule` fails for a repository with such an entry that no .gitmodules names.
func (i *invocation) held(ctx context.Context, top, path string) ([]submodule, error) {
	listed, err := i.git(ctx, filepath.Join(top, path), "ls-files", "--stage", "-z")
	if err != nil {
		return nil, err
	}
	var found []submodule
	for entry := range strings.SplitSeq(listed, "\x00") {
		rest, ok := strings.CutPrefix(entry, "160000 ")
		if !ok {
			continue
		}
		fields, name, _ := strings.Cut(rest, "\t")
		revision, _, _ := strings.Cut(fields, " ")
		one := submodule{path: filepath.Join(path, filepath.FromSlash(name)), revision: revision}
		if one.present, err = exists(filepath.Join(top, one.path, ".git")); err != nil {
			return nil, unwritable(err)
		}
		found = append(found, one)
		if !one.present {
			continue
		}
		inner, err := i.held(ctx, top, one.path)
		if err != nil {
			return nil, err
		}
		found = append(found, inner...)
	}
	return found, nil
}

// unused requires a machine on which only the baseline can supply an index. An earlier restore or a saved index would
// answer in its place.
func unused(s store, workspace wire.BaselineWorkspace) error {
	_, interrupted, err := s.journal()
	if err != nil {
		return err
	}
	_, restored, err := s.receipt()
	if err != nil {
		return err
	}
	if workspace.Prepared || workspace.Seedable || interrupted || restored {
		return reject(EvidenceMissing, "Verify in a new container, or with a new Kast store.",
			"%s holds a workspace, a saved index or an earlier restore, so it proves nothing about the baseline",
			workspace.StoreRoot)
	}
	return nil
}

// opened starts a Host in the checkout, waits for a complete answer and reads what that Host did.
func (i *invocation) opened(ctx context.Context, r request, workspace wire.BaselineWorkspace) (
	indexing wire.BaselineIndexing, err error) {
	result, err := i.prepare(ctx, r)
	if err != nil {
		return indexing, err
	}
	if result.Index != wire.BaselineIndexUseUsed {
		return indexing, reject(EvidenceMissing, "Produce the baseline with an index.", "%s", indexText[result.Index])
	}
	if err := i.ready(ctx, workspace); err != nil {
		return indexing, err
	}
	err = i.ask(ctx, &indexing, "indexing", workspace.Root)
	return indexing, err
}

// modelUsed requires that the Host in the new worktree at clean started from the model of the baseline and kept it.
// Without that, every user pays for the import and sees a correct answer, so nobody finds the cause. The offline build
// ran in the checkout at top alone, and what it left there is the usual difference between a producer and a user.
func (i *invocation) modelUsed(ctx context.Context, evidence wire.BaselineIndexing, top, clean string) error {
	if len(evidence.ModelReuse) == 0 {
		return reject(EvidenceMissing, "Report this with the lines above.",
			"the log of the Host shows no decision about the Gradle model")
	}
	// The Host decides again when a file changes, and it then imports the build unless the model is still current.
	refused := slices.IndexFunc(evidence.ModelReuse, func(decision wire.ManagedImportReuse) bool {
		return decision != wire.ManagedImportReuseCurrent
	})
	if refused < 0 {
		i.log("%s: the Host used the Gradle model of the baseline", clean)
		return nil
	}
	decision := evidence.ModelReuse[refused]
	again := "a new checkout imports the build again: " + string(decision)
	switch decision {
	case wire.ManagedImportReuseGeneratedSourcesAbsent:
		return reject(ModelNotUsed, "Add the task that generates the sources to \"generate\" in "+policyName+".", "%s", again)
	case wire.ManagedImportReuseArchivedCheckoutDiffers, wire.ManagedImportReuseBuildLogicChanged,
		wire.ManagedImportReuseInputsChanged:
		left, err := i.leftovers(ctx, top, clean, evidence.Uncompared)
		if err != nil {
			return err
		}
		if len(left) == 0 {
			return reject(ModelNotUsed, "Produce the baseline from a new clone of this commit.",
				"%s. The offline build left no path in %s outside the directories that Gradle and other tools own, so look "+
					"for a local file or another commit on the machine of the producer", again, top)
		}
		return reject(ModelNotUsed, "Let the build write into a build directory, or remove \"gradleModel\" from "+policyName+".",
			"%s. These paths in %s differ from the commit after the offline build:\n  %s", again, top,
			strings.Join(left, "\n  "))
	default:
		return reject(ModelNotUsed, "Produce the baseline again. If this repeats, report it with the lines above.", "%s", again)
	}
}

// leftovers names what differs from the commit in the checkout at top and has no name that the Host leaves out. A path
// that is absent from the worktree at clean comes first. One that is there can still be the cause, because the import
// in that worktree can have written it after the comparison.
func (i *invocation) leftovers(ctx context.Context, top, clean string, uncompared []string) ([]string, error) {
	status, err := i.git(ctx, top, "status", "--porcelain", "-z", "--ignored", "--untracked-files=normal", "--no-renames")
	if err != nil {
		return nil, err
	}
	var absent, present []string
	for entry := range strings.SplitSeq(status, "\x00") {
		if len(entry) < len("?? x") {
			continue
		}
		state, name := entry[:2], entry[3:]
		tracked := state != "??" && state != "!!"
		// Its owner can add the reference to the policy before the commit, and the Host does not compare that field.
		compared := !slices.ContainsFunc(strings.Split(name, "/"), func(part string) bool {
			return slices.Contains(uncompared, part)
		})
		if !compared || tracked && path.Base(name) == policyName {
			continue
		}
		if found, err := exists(filepath.Join(clean, filepath.FromSlash(name))); err != nil {
			return nil, unwritable(err)
		} else if found && !tracked {
			present = append(present, name)
		} else {
			absent = append(absent, name)
		}
	}
	left := append(absent, present...)
	return left[:min(len(left), maximumLeftovers)], nil
}

// indexed requires that IntelliJ took every library file and JDK file from the baseline.
func (i *invocation) indexed(workspace wire.BaselineWorkspace, indexing wire.BaselineIndexing) error {
	i.log("%s: %d scans; library files queued %d of %d; JDK files queued %d of %d", workspace.Root, indexing.Scans,
		indexing.Library.Queued, indexing.Library.Scanned, indexing.Jdk.Queued, indexing.Jdk.Scanned)
	if own := indexing.CheckoutLibrary; own.Scanned > 0 {
		i.log("%s: libraries that lie in the checkout itself, which a baseline does not hold; files queued %d of %d",
			workspace.Root, own.Queued, own.Scanned)
	}
	if defect := unproven(indexing); defect != "" {
		return reject(EvidenceMissing, "Produce the baseline again. If this repeats, report it with the lines above.",
			"%s\n  %s", defect, strings.Join(indexing.Queued, "\n  "))
	}
	_, err := i.out.Write([]byte("Verified " + workspace.Root + "\n"))
	return err
}

// unproven names what the evidence lacks. Absent evidence is never taken for an empty queue.
func unproven(indexing wire.BaselineIndexing) string {
	switch {
	case len(indexing.Unknown) > 0:
		return "IntelliJ indexed files of a kind that Kast does not know: " + indexing.Unknown[0]
	case indexing.Unread > 0:
		return "an indexing record has a form that Kast cannot read"
	case indexing.Scans == 0 || indexing.Library.Scanned == 0 || indexing.Jdk.Scanned == 0:
		return "no indexing record shows a scan of the libraries and the JDK"
	case indexing.Library.Queued > 0 || indexing.Jdk.Queued > 0:
		return "library or JDK files were indexed again"
	default:
		return ""
	}
}

func (i *invocation) git(ctx context.Context, directory string, arguments ...string) (string, error) {
	var said bytes.Buffer
	status, err := i.effects.Run(ctx, directory, nil, &said, append([]string{"git"}, arguments...)...)
	if err != nil || status != 0 {
		return "", reject(SourceUnfit, "Verify in a Git checkout.", "git %s ended with status %d: %s", arguments[0], status,
			strings.TrimSpace(said.String()))
	}
	return said.String(), nil
}
