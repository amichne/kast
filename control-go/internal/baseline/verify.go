package baseline

import (
	"bytes"
	"context"
	"os"
	"path/filepath"
	"slices"
	"strings"

	"github.com/amichne/kast/frontend/internal/wire"
)

// verify proves on this machine that a baseline saves the work that it promises: for the first checkout, and for a
// second worktree, whose index passes through this machine's own storage.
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
	if err := i.proven(ctx, r, workspace); err != nil {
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
	checkout := filepath.Join(parent, filepath.Base(strings.TrimSuffix(workspace.Root, nested)))
	sibling := filepath.Join(checkout, nested)
	if _, err := i.git(ctx, workspace.Root, "worktree", "add", "--detach", checkout, "HEAD"); err != nil {
		return err
	}
	defer func() {
		// The caller's context can be over. The worktree is this command's own.
		ctx := context.WithoutCancel(ctx)
		_ = i.kast(ctx, i.effects.Log, "stop", "--workspace", sibling)
		_, _ = i.git(ctx, workspace.Root, "worktree", "remove", "--force", checkout)
	}()
	// One Host at a time, and a stopped Host is what gives its index to a new workspace.
	if err := i.kast(ctx, i.effects.Log, "stop", "--workspace", workspace.Root); err != nil {
		return err
	}
	second := *i
	second.directory = sibling
	other, err := second.describe(ctx)
	if err != nil {
		return err
	}
	return second.proven(ctx, r, other)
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

func (i *invocation) proven(ctx context.Context, r request, workspace wire.BaselineWorkspace) error {
	result, err := i.prepare(ctx, r)
	if err != nil {
		return err
	}
	if result.Index != wire.BaselineIndexUseUsed {
		return reject(EvidenceMissing, "Produce the baseline with an index.", "%s", indexText[result.Index])
	}
	if err := i.ready(ctx, workspace); err != nil {
		return err
	}
	var indexing wire.BaselineIndexing
	if err := i.ask(ctx, &indexing, "indexing", workspace.Root); err != nil {
		return err
	}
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
	_, err = i.out.Write([]byte("Verified " + workspace.Root + "\n"))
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
