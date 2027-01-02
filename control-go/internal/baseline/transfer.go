package baseline

import (
	"archive/zip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"sync"
	"syscall"
	"time"

	"github.com/amichne/kast/frontend/internal/baseline/archive"
	"github.com/amichne/kast/frontend/internal/wire"
)

// stage downloads and checks every component that fits, and returns what a commit must do with them. An error is an
// observation, a signal, or a local failure; none of them changed anything that Kast or Gradle reads.
func (i *invocation) stage(ctx context.Context, s store, seen observation, workspace wire.BaselineWorkspace) (
	journal wire.BaselineJournal, err error) {
	moving := seen.moving()
	var targets []string
	for _, candidate := range moving {
		if candidate.Blob.Kind == wire.BaselineComponentKindWorkspaceIndex {
			continue
		}
		selected, err := selection(candidate.Blob.Kind, seen.gradleVersion)
		if err != nil {
			return journal, err
		}
		targets = append(targets, filepath.Join(workspace.GradleHome, filepath.FromSlash(selected.Root())))
	}
	if err := roomFor(moving, s.directory, targets); err != nil {
		return journal, err
	}
	staging, err := os.MkdirTemp(s.directory, stagingPrefix)
	if err != nil {
		return journal, unwritable(err)
	}
	defer func() {
		if err != nil {
			os.RemoveAll(staging)
		}
	}()
	var index []wire.BaselineMove
	var moves []wire.BaselineMove
	var transfers []func(context.Context) error
	for _, candidate := range moving {
		blob := candidate.Blob
		if blob.Kind == wire.BaselineComponentKindWorkspaceIndex {
			path := filepath.Join(staging, "index.zip")
			index = append(index, wire.NewBaselineMove(candidate, wire.BaselineMoveFrom(path), ""))
			transfers = append(transfers, func(ctx context.Context) error { return i.fetchIndex(ctx, seen, blob, path) })
			continue
		}
		selected, err := selection(blob.Kind, seen.gradleVersion)
		if err != nil {
			return journal, err
		}
		// Each component gets its own directory, so that parallel transfers share no parent.
		home, below := filepath.Join(staging, string(blob.Kind)), filepath.FromSlash(selected.Root())
		if err := os.Mkdir(home, 0o700); err != nil {
			return journal, unwritable(err)
		}
		moves = append(moves, wire.NewBaselineMove(candidate, wire.BaselineMoveFrom(filepath.Join(home, below)),
			wire.BaselineMoveTo(filepath.Join(workspace.GradleHome, below))))
		transfers = append(transfers, func(ctx context.Context) error {
			return i.fetchComponent(ctx, seen, blob, selected, home)
		})
	}
	if err := together(ctx, transfers); err != nil {
		return journal, err
	}
	receipt := wire.NewBaselineReceipt(wire.BaselineSchemaVersion, wire.BaselineReceiptId(randomName()),
		wire.BaselineReceiptReference(seen.plan.Reference), wire.BaselineReceiptDigest(seen.artifact.Digest()), seen.source,
		wire.BaselineReceiptMachine(workspace.Machine), "", []wire.BaselineRestored{},
		some(slices.DeleteFunc(slices.Clone(seen.plan.Candidates), fits)))
	if err := seen.inherit(&receipt, moves); err != nil {
		return journal, err
	}
	journal = wire.NewBaselineJournal(wire.BaselineSchemaVersion, wire.BaselineJournalWorkspace(workspace.Root),
		wire.BaselineJournalStaging(staging), some(index),
		some(inOrder(moves)), receipt)
	if seen.request.replace {
		action, retired := wire.BaselineJournalActionReplace, filepath.Join(s.directory, retiredPrefix+receipt.Id)
		journal.Action, journal.Retired = &action, &retired
		journal.GradleVersion, journal.GradleHome = &seen.gradleVersion, &workspace.GradleHome
	}
	return journal, nil
}

// inherit keeps what earlier restores supplied. A component that this baseline also names belongs to it, and another
// one stays in the record while its files do.
func (o observation) inherit(receipt *wire.BaselineReceipt, moves []wire.BaselineMove) error {
	if o.held == nil {
		return nil
	}
	named := map[string]bool{}
	for _, move := range moves {
		named[move.To] = true
	}
	for _, candidate := range o.plan.Candidates {
		if restored, stays := o.stays[candidate.Blob.Kind]; stays {
			receipt.Restored = append(receipt.Restored, restored)
			named[restored.Target] = true
			if restored.Target == "" {
				receipt.Donor = o.held.Donor
			}
		}
	}
	var earlier []wire.BaselineRestored
	for _, restored := range supplied(*o.held) {
		if restored.Target == "" || named[restored.Target] {
			continue
		}
		present, err := exists(restored.Target)
		if err != nil {
			return unwritable(err)
		}
		if present {
			named[restored.Target] = true
			earlier = append(earlier, restored)
		}
	}
	if earlier != nil {
		receipt.Earlier = &earlier
	}
	return nil
}

// some keeps an empty list a list, because a reader requires one.
func some[T any](values []T) []T {
	if values == nil {
		return []T{}
	}
	return values
}

// inOrder puts each component after those that it needs, whatever order the manifest has.
func inOrder(moves []wire.BaselineMove) (ordered []wire.BaselineMove) {
	for _, kind := range gradleComponents {
		for _, move := range moves {
			if move.Candidate.Blob.Kind == kind {
				ordered = append(ordered, move)
			}
		}
	}
	return ordered
}

// together runs the transfers in parallel. The first failure stops the others and is the result.
func together(ctx context.Context, transfers []func(context.Context) error) error {
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	var group sync.WaitGroup
	for _, transfer := range transfers {
		group.Go(func() {
			if err := transfer(ctx); err != nil {
				cancel(err)
			}
		})
	}
	group.Wait()
	return context.Cause(ctx)
}

// remembering keeps the error of a source, because an archive reader reports it only as a damaged archive.
type remembering struct {
	io.Reader
	failure error
}

func (r *remembering) Read(buffer []byte) (int, error) {
	count, err := r.Reader.Read(buffer)
	if err != nil && !errors.Is(err, io.EOF) {
		r.failure = err
	}
	return count, err
}

// receive passes one verified blob to consume. The source checks length and digest at the end of the stream, so the
// rest is read in every case: damaged bytes then have that reason and not a guess about the archive.
func (i *invocation) receive(ctx context.Context, seen observation, blob wire.BaselineBlob,
	consume func(io.Reader) error) error {
	stream, err := seen.artifact.Blob(ctx, blob.Digest)
	if err != nil {
		return err
	}
	defer stream.Close()
	started := time.Now()
	reader := &remembering{Reader: stream}
	consumed := consume(reader)
	if reader.failure == nil && ctx.Err() == nil {
		_, _ = io.Copy(io.Discard, reader)
	}
	if reader.failure != nil {
		return reader.failure
	}
	if consumed == nil {
		i.log("%s: %s in %.1f s", blob.Kind, size(blob.Bytes), time.Since(started).Seconds())
	}
	return consumed
}

func (i *invocation) fetchComponent(ctx context.Context, seen observation, blob wire.BaselineBlob,
	selected archive.Selection, home string) error {
	return i.receive(ctx, seen, blob, func(stream io.Reader) error {
		limits := archive.Limits{ExpandedBytes: blob.ExpandedBytes, Entries: blob.Entries}
		found, err := archive.Extract(ctx, stream, home, selected, limits)
		if err != nil {
			return err
		}
		return exact(blob, found)
	})
}

func exact(blob wire.BaselineBlob, found archive.Summary) error {
	if found.Content != blob.Content || found.Entries != blob.Entries || found.ExpandedBytes != blob.ExpandedBytes {
		return &spoiled{wire.BaselineObservationManifestInvalid, string(blob.Kind) + " holds other files than the manifest says"}
	}
	return nil
}

func (i *invocation) fetchIndex(ctx context.Context, seen observation, blob wire.BaselineBlob, path string) error {
	return i.receive(ctx, seen, blob, func(stream io.Reader) error {
		file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
		if err != nil {
			return &spoiled{wire.BaselineObservationStorageUnavailable, err.Error()}
		}
		_, err = io.Copy(file, stream)
		if err = errors.Join(err, file.Close()); err != nil {
			return &spoiled{wire.BaselineObservationStorageUnavailable, err.Error()}
		}
		found, err := indexSummary(path)
		if err != nil {
			return &spoiled{wire.BaselineObservationManifestInvalid, err.Error()}
		}
		return exact(blob, found)
	})
}

// indexSummary measures an index archive from its directory. Its content is the digest of the file, because the file
// itself is what import reads.
func indexSummary(path string) (found archive.Summary, err error) {
	file, err := os.Open(path)
	if err != nil {
		return found, err
	}
	defer file.Close()
	hash := sha256.New()
	length, err := io.Copy(hash, file)
	if err != nil {
		return found, err
	}
	directory, err := zip.NewReader(file, length)
	if err != nil {
		return found, fmt.Errorf("the index is not a ZIP archive: %w", err)
	}
	for _, entry := range directory.File {
		if entry.UncompressedSize64 > maximumExpandedBytes || len(directory.File) > maximumEntries {
			return found, errors.New("the index is larger than Kast accepts")
		}
		found.ExpandedBytes += int64(entry.UncompressedSize64)
	}
	found.Entries, found.Content = int64(len(directory.File)), hex.EncodeToString(hash.Sum(nil))
	return found, nil
}

// roomFor checks that the renames and the bytes are possible before the first transfer.
func roomFor(candidates []wire.BaselineCandidate, staging string, targets []string) error {
	short := func(format string, values ...any) error {
		return &spoiled{wire.BaselineObservationStorageUnavailable, fmt.Sprintf(format, values...)}
	}
	for _, target := range targets {
		above, err := nearest(filepath.Dir(target))
		if err == nil {
			err = movable(staging, above)
		}
		if err != nil {
			return short("a restore cannot move files from %s to %s: %v", staging, above, err)
		}
	}
	var needed int64
	for _, candidate := range candidates {
		needed += candidate.Blob.ExpandedBytes
		if candidate.Blob.Kind == wire.BaselineComponentKindWorkspaceIndex {
			needed += candidate.Blob.Bytes
		}
	}
	var disk syscall.Statfs_t
	if err := syscall.Statfs(staging, &disk); err != nil {
		return short("%v", err)
	}
	if free := int64(disk.Bavail) * int64(disk.Bsize); free < needed {
		return short("%s has %s free, and the baseline needs %s", staging, size(free), size(needed))
	}
	return nil
}

// movable moves an empty directory there and deletes it. Only a real move shows the limits of mounts, permissions and
// file types: two mounts of one disk have the same device number, and a move between them still fails.
func movable(from, to string) error {
	probe, err := os.MkdirTemp(from, stagingPrefix+"probe-")
	if err != nil {
		return err
	}
	moved := filepath.Join(to, "."+filepath.Base(probe))
	if err := os.Rename(probe, moved); err != nil {
		return errors.Join(err, os.Remove(probe))
	}
	return os.Remove(moved)
}

// nearest is the path itself or its first parent that exists.
func nearest(path string) (string, error) {
	for {
		found, err := exists(path)
		if found || err != nil || path == filepath.Dir(path) {
			return path, err
		}
		path = filepath.Dir(path)
	}
}
