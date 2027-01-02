package baseline

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json/jsontext"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/amichne/kast/frontend/internal/baseline/archive"
	"github.com/amichne/kast/frontend/internal/baseline/source"
	"github.com/amichne/kast/frontend/internal/wire"
)

// buildAttempts and buildPause bound the repetition of a producer's build. A repository server that limits requests
// answers again after a pause, and Gradle keeps what it already downloaded.
const (
	buildAttempts = 3
	buildPause    = 30 * time.Second
)

// produce prepares the checkout, saves its index, packs its Gradle home and writes one local layout.
func (i *invocation) produce(ctx context.Context, o options) error {
	if o.output == "" {
		return reject(UsageRejected, usage, "--output names the new directory")
	}
	output := o.output
	if !filepath.IsAbs(output) {
		output = filepath.Join(i.caller, output)
	}
	if found, err := exists(output); found || err != nil {
		return reject(OutputUnfit, "Name a directory that does not exist.", "%s exists already", output)
	}
	workspace, err := i.describe(ctx)
	if err != nil {
		return err
	}
	revision, err := i.sourceOf(ctx, workspace.Root)
	if err != nil {
		return err
	}
	if err := i.nameAbsentSubmodules(ctx, workspace.Root); err != nil {
		return err
	}
	// A wrong path would show only after the build and the complete index.
	if wanted := workspace.Settings.Readiness; wanted.Name != "" {
		if found, err := exists(filepath.Join(workspace.Root, wanted.File)); !found || err != nil {
			return reject(EvidenceMissing, "Correct \"readiness\" in "+policyName+".", "the checkout has no file %s", wanted.File)
		}
	}
	tasks := append(append([]string{}, workspace.Settings.Prepare...), workspace.Settings.Generate...)
	if len(workspace.Settings.Prepare) == 0 {
		i.log("%s names no \"prepare\" task, so the baseline holds only what the IDE import resolves; "+
			"an offline Gradle build can need more", policyName)
	}
	if err := i.repeated(ctx, func() error { return i.gradle(ctx, workspace, tasks) }); err != nil {
		return err
	}
	if err := i.settleWorkspace(ctx, workspace); err != nil {
		return err
	}
	if err := i.ready(ctx, workspace); err != nil {
		return err
	}
	if err := i.portable(ctx, workspace); err != nil {
		return err
	}
	// The files stay on the file system of the output, because the layout takes them by rename.
	private, err := os.MkdirTemp(filepath.Dir(output), ".kast-baseline-")
	if err != nil {
		return unwritable(err)
	}
	defer os.RemoveAll(private)
	index := filepath.Join(private, "index.zip")
	export := []string{"index", "export", "--workspace", workspace.Root, "--output", index}
	if workspace.Settings.GradleModel {
		export = append(export, "--include-project")
	}
	for _, kind := range gradleComponents {
		selected, err := selection(kind, workspace.GradleVersion)
		if err != nil {
			return reject(SourceUnfit, "Add a Gradle wrapper that names a release.", "%v", err)
		}
		if selected.TimedByContent() {
			export = append(export, "--content-times", selected.Root())
		}
	}
	if err := i.kast(ctx, i.effects.Log, export...); err != nil {
		return err
	}
	// A daemon can still write to the Gradle home. One that does not stop is found by the pack, which reads twice.
	if err := i.wrapper(ctx, workspace, "--stop"); err != nil {
		return err
	}
	blobs, layers, err := i.pack(ctx, workspace, private, index)
	if err != nil {
		return err
	}
	if after, err := i.sourceOf(ctx, workspace.Root); err != nil {
		return err
	} else if after != revision {
		return reject(SourceUnfit, retryAdvice, "the checkout moved from %s to %s", revision.Revision, after.Revision)
	}
	config, err := i.compose(ctx, workspace, revision, blobs, index)
	if err != nil {
		return err
	}
	digest, err := source.WriteLayout(output, source.Variant{Platform: workspace.Platform, StoreRoot: workspace.StoreRoot},
		config, layers)
	if err != nil {
		return reject(OutputUnfit, "Correct the cause, then run the same command again.", "%v", err)
	}
	var total int64
	for _, blob := range blobs {
		total += blob.Bytes
	}
	if i.json {
		production := wire.NewBaselineProduced(wire.BaselineSchemaVersion, wire.BaselineProducedReference("oci:"+output),
			wire.BaselineProducedDigest(digest), revision, blobs)
		return i.document(production)
	}
	fmt.Fprintf(i.out, "Baseline: oci:%s\nDigest: %s\nSource: %s at %s\n", output, digest, revision.Repository, revision.Revision)
	for _, blob := range blobs {
		fmt.Fprintf(i.out, "  %-22s %10s, %s on disk\n", blob.Kind, size(blob.Bytes), size(blob.ExpandedBytes))
	}
	_, err = fmt.Fprintf(i.out, "Transfer: %s\n", size(total))
	return err
}

func (i *invocation) repeated(ctx context.Context, build func() error) error {
	for attempt := 1; ; attempt++ {
		err := build()
		var failed *Rejection
		if !errors.As(err, &failed) || failed.Failure != BuildFailed || attempt == buildAttempts {
			return err
		}
		i.log("attempt %d of %d failed; trying again in %s", attempt, buildAttempts, buildPause)
		i.effects.Pause(ctx, buildPause)
	}
}

// ready asks for the policy's declaration. Its answer must be complete.
func (i *invocation) ready(ctx context.Context, workspace wire.BaselineWorkspace) error {
	wanted := workspace.Settings.Readiness
	if wanted.Name == "" {
		return nil
	}
	var answer bytes.Buffer
	status, err := i.effects.Run(ctx, workspace.Root, nil, &answer,
		i.executable, "uses", "--name", wanted.Name, "--file", wanted.File)
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if err != nil || status != 0 {
		_, _ = i.effects.Log.Write(answer.Bytes())
		return reject(EvidenceMissing, "Correct \"readiness\" in "+policyName+", or the cause above.",
			"`kast uses --name %s --file %s` gave no complete answer", wanted.Name, wanted.File)
	}
	return nil
}

// portable refuses a build that reads files which no component holds. Each consumer would index them again and could
// not build offline.
func (i *invocation) portable(ctx context.Context, workspace wire.BaselineWorkspace) error {
	var indexing wire.BaselineIndexing
	if err := i.ask(ctx, &indexing, "indexing", workspace.Root); err != nil {
		return err
	}
	if len(indexing.Obstacles) == 0 {
		return nil
	}
	found := obstacleText[indexing.Obstacles[0]]
	return reject(SourceUnfit, found.next, "%s", found.cause)
}

// nameAbsentSubmodules logs each submodule that is not checked out. It does not stop, because a build can do without
// some of them, such as one with documents.
func (i *invocation) nameAbsentSubmodules(ctx context.Context, root string) error {
	top, err := i.top(ctx, root)
	if err != nil {
		return err
	}
	held, err := i.held(ctx, top, "")
	for _, one := range held {
		if !one.present {
			i.log("the submodule %s is not checked out, so the baseline holds nothing for it", one.path)
		}
	}
	return err
}

// sourceOf names the commit that a baseline is made from. A changed tracked file would make that claim false.
func (i *invocation) sourceOf(ctx context.Context, root string) (found wire.BaselineSource, err error) {
	git := func(arguments ...string) (string, error) {
		var answer bytes.Buffer
		status, err := i.effects.Run(ctx, root, nil, &answer, append([]string{"git"}, arguments...)...)
		if err == nil && status != 0 {
			err = fmt.Errorf("git %s ended with status %d", arguments[0], status)
		}
		return strings.TrimSpace(answer.String()), err
	}
	const next = "Produce a baseline from a clean Git checkout with a remote."
	revision, err := git("rev-parse", "HEAD")
	if err != nil {
		return found, reject(SourceUnfit, next, "%v", err)
	}
	changed, err := i.changedFiles(ctx, root)
	if err != nil {
		return found, err
	}
	if changed != "" {
		return found, reject(SourceUnfit, next, "the checkout has changed files: %.300s", changed)
	}
	remote, err := git("remote", "get-url", "origin")
	if err != nil {
		return found, reject(SourceUnfit, next, "the checkout has no remote named origin")
	}
	return wire.NewBaselineSource(wire.BaselineSourceRepository(withoutCredential(remote)),
		wire.BaselineSourceRevision(revision)), nil
}

// changedFiles lists the changed tracked files of the checkout around root, and after them those of each submodule in it.
// The option overrides submodule.NAME.ignore, which can hide a changed submodule, but only for the submodules of the
// repository that Git asks. So each repository answers for its own.
func (i *invocation) changedFiles(ctx context.Context, root string) (string, error) {
	top, err := i.top(ctx, root)
	if err != nil {
		return "", err
	}
	held, err := i.held(ctx, top, "")
	if err != nil {
		return "", err
	}
	var changed []string
	for _, repository := range append([]submodule{{present: true}}, held...) {
		if !repository.present {
			continue
		}
		answer, err := i.git(ctx, filepath.Join(top, repository.path), "status", "--porcelain", "--untracked-files=no",
			"--ignore-submodules=untracked")
		if err != nil {
			return "", err
		}
		if answer = strings.TrimSpace(answer); answer != "" && repository.path != "" {
			answer = "in the submodule " + repository.path + ": " + answer
		}
		if answer != "" {
			changed = append(changed, answer)
		}
	}
	return strings.Join(changed, "; "), nil
}

// top is the root of the Git checkout that holds the Gradle root.
func (i *invocation) top(ctx context.Context, root string) (string, error) {
	top, err := i.git(ctx, root, "rev-parse", "--show-toplevel")
	return strings.TrimSpace(top), err
}

// withoutCredential keeps an address that people can open. A remote can carry a token in its user part.
func withoutCredential(remote string) string {
	address, err := url.Parse(remote)
	if err != nil || address.Host == "" {
		// The short SSH form, such as git@host:owner/name, holds no secret.
		_, rest, found := strings.Cut(remote, "@")
		if found {
			return rest
		}
		return remote
	}
	address.User, address.RawQuery, address.Fragment = nil, "", ""
	return address.String()
}

// pack writes one file for each component that the Gradle home has. The product refuses the index when it needs a
// component that is absent.
func (i *invocation) pack(ctx context.Context, workspace wire.BaselineWorkspace, private, index string) (
	blobs []wire.BaselineBlob, layers []source.LayoutBlob, err error) {
	packed := make([]*wire.BaselineBlob, len(gradleComponents))
	var transfers []func(context.Context) error
	for position, kind := range gradleComponents {
		if kind == wire.BaselineComponentKindGradleBuildCache && !workspace.Settings.GradleBuildCache {
			continue
		}
		selected, err := selection(kind, workspace.GradleVersion)
		if err != nil {
			return nil, nil, reject(SourceUnfit, "Add a Gradle wrapper that names a release.", "%v", err)
		}
		transfers = append(transfers, func(ctx context.Context) error {
			started := time.Now()
			blob, err := packComponent(ctx, workspace.GradleHome, filepath.Join(private, string(kind)), kind, selected)
			var absent *archive.Rejection
			if errors.As(err, &absent) && absent.Failure == archive.ComponentAbsent {
				return nil
			}
			// Gradle makes some directories before it has a file for them. Nothing in them is work to save.
			if err == nil && blob.ExpandedBytes > 0 {
				packed[position] = &blob
				i.log("%s: %s in %.1f s", kind, size(blob.Bytes), time.Since(started).Seconds())
			}
			return err
		})
	}
	if err := together(ctx, transfers); err != nil {
		var unfit *archive.Rejection
		if errors.As(err, &unfit) && unfit.Failure != archive.Interrupted {
			return nil, nil, reject(SourceUnfit, retryAdvice, "%v", unfit)
		}
		return nil, nil, err
	}
	for position, kind := range gradleComponents {
		if packed[position] != nil {
			blobs = append(blobs, *packed[position])
			layers = append(layers, source.LayoutBlob{MediaType: mediaGradle, Path: filepath.Join(private, string(kind))})
		}
	}
	found, err := indexSummary(index)
	if err != nil {
		return nil, nil, unwritable(err)
	}
	info, err := os.Stat(index)
	if err != nil {
		return nil, nil, unwritable(err)
	}
	// The content of the index is the digest of its file.
	blobs = append(blobs, wire.NewBaselineBlob(wire.BaselineComponentKindWorkspaceIndex,
		wire.BaselineBlobDigest("sha256:"+found.Content), info.Size(), found.ExpandedBytes, found.Entries,
		wire.BaselineBlobContent(found.Content)))
	return blobs, append(layers, source.LayoutBlob{MediaType: mediaIndex, Path: index}), nil
}

func packComponent(ctx context.Context, home, path string, kind wire.BaselineComponentKind, selected archive.Selection) (
	blob wire.BaselineBlob, err error) {
	file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		return blob, unwritable(err)
	}
	hash := sha256.New()
	found, err := archive.Pack(ctx, io.MultiWriter(file, hash), home, selected)
	length, measured := file.Seek(0, io.SeekCurrent)
	if closed := errors.Join(measured, file.Close()); err == nil && closed != nil {
		err = unwritable(closed)
	}
	if err != nil {
		return blob, err
	}
	return wire.NewBaselineBlob(kind, wire.BaselineBlobDigest("sha256:"+hex.EncodeToString(hash.Sum(nil))), length,
		found.ExpandedBytes, found.Entries, wire.BaselineBlobContent(found.Content)), nil
}

// compose returns the manifest, which only the product writes.
func (i *invocation) compose(ctx context.Context, workspace wire.BaselineWorkspace, revision wire.BaselineSource,
	blobs []wire.BaselineBlob, index string) ([]byte, error) {
	production, err := json.Marshal(wire.NewBaselineProduction(wire.BaselineSchemaVersion, revision, blobs,
		wire.BaselineProductionIndex(index)))
	if err != nil {
		return nil, unwritable(err)
	}
	var manifest jsontext.Value
	if err := i.askAbout(ctx, production, &manifest, "compose", workspace.Root); err != nil {
		return nil, err
	}
	return manifest, nil
}
