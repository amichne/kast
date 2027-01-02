package baseline

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"

	"github.com/amichne/kast/frontend/internal/baseline/archive"
	"github.com/amichne/kast/frontend/internal/wire"
)

// This file changes a machine from one restored baseline to another. The order is the proof against an interruption:
//
//  1. Every new byte is staged and verified, and nothing that Gradle or Kast reads has changed.
//  2. The journal is durable.
//  3. The index is imported, and the workspace of the checkout is retired, so that the next one starts from that index.
//  4. Each target moves beneath the retired directory, and its staged component takes its place.
//  5. The receipt is durable. From here a later process only goes forward. Before it, one that cannot go forward goes back.
//  6. What Gradle downloaded moves from the retired targets to the new ones, and the rest of them is deleted.
//
// Each step finds its own completed result, so the journal records no progress.

// A step is one change of the disk that an interruption can follow.
type step struct {
	name string
	run  func(ctx context.Context) error
}

func actionOf(journal wire.BaselineJournal) wire.BaselineJournalAction {
	if journal.Action == nil {
		return wire.BaselineJournalActionRestore
	}
	return *journal.Action
}

// surveyed adds to a plan what a replacement does with the files of this machine, and who prevents it. A component that
// stays is read also, because a file of unknown origin stops a change wherever it is.
func (i *invocation) surveyed(ctx context.Context, seen *observation, workspace wire.BaselineWorkspace) error {
	held := ""
	if seen.held != nil {
		held = seen.held.Digest
	}
	var kept, discarded archive.Tally
	var unknown archive.Strangers
	stays := []wire.BaselineComponentKind{}
	for _, candidate := range seen.plan.Candidates {
		_, same := seen.stays[candidate.Blob.Kind]
		if same {
			stays = append(stays, candidate.Blob.Kind)
		}
		if candidate.Blob.Kind == wire.BaselineComponentKindWorkspaceIndex {
			continue
		}
		survey, err := inspect(ctx, workspace.GradleHome, candidate.Blob.Kind, seen.gradleVersion)
		if err != nil {
			return err
		}
		unknown.Add(survey.Strangers)
		if !same {
			kept.Add(survey.Kept)
			discarded.Add(survey.Discarded)
		}
	}
	users, err := i.users(ctx, *seen, workspace, "check")
	if err != nil {
		return err
	}
	change := wire.NewBaselineChange(wire.BaselineChangeHeld(held), stays, wire.NewBaselineTally(kept.Entries, kept.Bytes),
		wire.NewBaselineTally(discarded.Entries, discarded.Bytes), unknownFiles(unknown), users)
	observed, detail := seen.plan.Observation, seen.plan.Detail
	if failure := obstacle(change); observed == wire.BaselineObservationCompatible && failure != nil {
		observed, detail = failure.observation, failure.detail
	}
	seen.plan = seen.request.plan(observed, detail, seen.plan.Candidates)
	seen.plan.Change = &change
	return nil
}

// obstacle is the first reason that prevents a replacement, or nil.
func obstacle(change wire.BaselineChange) *spoiled {
	if change.Unknown.Total > 0 {
		return &spoiled{wire.BaselineObservationUnknownFiles,
			fmt.Sprintf("Kast cannot prove who wrote %d files, such as %s", change.Unknown.Total, plain(change.Unknown.Paths[0].Path))}
	}
	return inUse(change.Users)
}

func inUse(users []wire.BaselineUser) *spoiled {
	if len(users) == 0 {
		return nil
	}
	return &spoiled{wire.BaselineObservationInUse, fmt.Sprintf("%d processes use the files, such as the %s of %s",
		len(users), userText[users[0].Kind], plain(users[0].Project))}
}

func unknownFiles(strangers archive.Strangers) wire.BaselineUnknownFiles {
	paths := []wire.BaselineUnknownPath{}
	for _, stranger := range strangers.Named {
		paths = append(paths, wire.NewBaselineUnknownPath(wire.BaselineUnknownPathPath(stranger.Path),
			wire.BaselineUnknownPathReason(stranger.Reason)))
	}
	return wire.NewBaselineUnknownFiles(strangers.Total, paths)
}

func inspect(ctx context.Context, home string, kind wire.BaselineComponentKind, gradleVersion string) (archive.Survey, error) {
	selected, err := selection(kind, gradleVersion)
	if err != nil {
		return archive.Survey{}, err
	}
	return archive.Inspect(ctx, home, selected)
}

// users are the processes that a replacement must not disturb. With "stop", the product first stops the idle ones of
// this checkout, and it proves that the workspace can be removed. A change that moves no file of Gradle disturbs nobody
// else.
func (i *invocation) users(ctx context.Context, seen observation, workspace wire.BaselineWorkspace, request string) (
	[]wire.BaselineUser, error) {
	moving := seen.moving()
	if len(moving) == 0 {
		return []wire.BaselineUser{}, nil
	}
	scope := "workspace"
	if slices.ContainsFunc(moving, func(candidate wire.BaselineCandidate) bool {
		return candidate.Blob.Kind != wire.BaselineComponentKindWorkspaceIndex
	}) {
		scope = "gradle-home"
	}
	var vacancy wire.BaselineVacancy
	err := i.ask(ctx, &vacancy, "vacate", workspace.Root, request, scope)
	return some(vacancy.Users), err
}

// cleared looks once more, right before the journal. A download takes minutes, and only the staged files show an edit
// of a released file that kept its time.
func (i *invocation) cleared(ctx context.Context, seen observation, journal wire.BaselineJournal,
	workspace wire.BaselineWorkspace) error {
	change := seen.plan.Change
	var err error
	if change.Users, err = i.users(ctx, seen, workspace, "stop"); err != nil {
		return err
	}
	var unknown archive.Strangers
	for _, candidate := range seen.plan.Candidates {
		if candidate.Blob.Kind == wire.BaselineComponentKindWorkspaceIndex {
			continue
		}
		survey, err := inspect(ctx, workspace.GradleHome, candidate.Blob.Kind, seen.gradleVersion)
		if err != nil {
			return err
		}
		unknown.Add(survey.Strangers)
		if _, same := seen.stays[candidate.Blob.Kind]; !same {
			changed, err := survey.Changed(ctx, filepath.Join(journal.Staging, string(candidate.Blob.Kind)))
			if err != nil {
				return err
			}
			unknown.Add(changed)
		}
	}
	change.Unknown = unknownFiles(unknown)
	if failure := obstacle(*change); failure != nil {
		return failure
	}
	return nil
}

// exchange is one move of a replacement. Its home is a directory beneath the retired one, and the old target waits
// there with the same path that it has in the Gradle home.
type exchange struct {
	move              wire.BaselineMove
	kind              wire.BaselineComponentKind
	home, below       string
	gradle            string
	gradleVersion     string
	directory, change string
}

// absentMarker records that a target did not exist, so that a return deletes what took its place.
const absentMarker = "absent"

func exchangeOf(journal wire.BaselineJournal, move wire.BaselineMove) exchange {
	kind := move.Candidate.Blob.Kind
	below := strings.TrimPrefix(move.From, filepath.Join(journal.Staging, string(kind))+string(filepath.Separator))
	return exchange{move: move, kind: kind, home: filepath.Join(*journal.Retired, string(kind)), below: below,
		gradle:        strings.TrimSuffix(move.To, string(filepath.Separator)+below),
		gradleVersion: *journal.GradleVersion, directory: *journal.Retired, change: journal.Receipt.Id}
}

// taken reports that a home already holds a target or the record of an absent one.
func (e exchange) taken(home string) (bool, error) {
	held, err := exists(filepath.Join(home, e.below))
	if held || err != nil {
		return held, err
	}
	return exists(filepath.Join(home, absentMarker))
}

func (e exchange) began() (bool, error) { return e.taken(e.home) }

// free is a home that holds nothing yet.
func (e exchange) free(name string) (string, error) {
	for home, count := name, 1; ; home, count = name+"-"+strconv.Itoa(count), count+1 {
		if taken, err := e.taken(home); err != nil || !taken {
			return home, err
		}
	}
}

// retire moves the target away. Without its staged component, an earlier process completed the exchange.
func (e exchange) retire(context.Context) error {
	staged, err := exists(e.move.From)
	if err != nil || !staged {
		return wrapped(err)
	}
	present, err := exists(e.move.To)
	if err != nil {
		return unwritable(err)
	}
	if present {
		return wrapped(e.away(e.home))
	}
	if began, err := e.began(); err != nil || began {
		return wrapped(err)
	}
	if err := os.MkdirAll(e.home, 0o700); err != nil {
		return unwritable(err)
	}
	return wrapped(errors.Join(os.WriteFile(filepath.Join(e.home, absentMarker), nil, 0o600), syncDirectory(e.home),
		syncDirectory(e.directory)))
}

// away moves what is at the target into a free home.
func (e exchange) away(name string) error {
	home, err := e.free(name)
	if err != nil {
		return err
	}
	to := filepath.Join(home, e.below)
	if err := os.MkdirAll(filepath.Dir(to), 0o700); err != nil {
		return err
	}
	if err := os.Rename(e.move.To, to); err != nil {
		// This home is free, so it holds only the new directories.
		return errors.Join(err, os.RemoveAll(home))
	}
	return errors.Join(syncDirectory(filepath.Dir(to)), syncDirectory(home), syncDirectory(e.directory))
}

// exchangeAttempts bounds the exchanges with a process that makes the target again.
const exchangeAttempts = 5

func (e exchange) place(ctx context.Context) error {
	for range exchangeAttempts {
		occupied, err := place(e.move)
		if err != nil || !occupied {
			return wrapped(err)
		}
		if err := e.retire(ctx); err != nil {
			return err
		}
	}
	return reject(StoreBusy, retryAdvice, "another process makes %s again", e.move.To)
}

// giveBack puts the old target in its place. An old target that is not here any more is there already.
func (e exchange) giveBack(context.Context) error {
	old, marker := filepath.Join(e.home, e.below), filepath.Join(e.home, absentMarker)
	held, err := exists(old)
	if err != nil {
		return unwritable(err)
	}
	absent, err := exists(marker)
	if err != nil || !held && !absent {
		return wrapped(err)
	}
	present, err := exists(e.move.To)
	if err == nil && present {
		err = e.away(e.home + "-undone")
	}
	if err != nil {
		return unwritable(err)
	}
	if absent {
		return wrapped(errors.Join(os.Remove(marker), syncDirectory(e.home)))
	}
	parent := filepath.Dir(e.move.To)
	return wrapped(errors.Join(os.MkdirAll(parent, 0o700), os.Rename(old, e.move.To), syncDirectory(parent)))
}

// release ends the wait of each retired target of this component. What Gradle downloaded goes to the new target when
// carry asks for it. A tree with a file of unknown origin is never deleted.
func (e exchange) release(ctx context.Context, i *invocation, s store, carry bool) error {
	entries, err := os.ReadDir(e.directory)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return unwritable(err)
	}
	for _, entry := range entries {
		if name, _, _ := strings.Cut(entry.Name(), "-"); name != string(e.kind) {
			continue
		}
		home := filepath.Join(e.directory, entry.Name())
		survey, err := inspect(ctx, home, e.kind, e.gradleVersion)
		if err != nil {
			return err
		}
		// An edit of a released file can keep its time. Only the same file in the tree that stays shows it.
		changed, err := survey.Changed(ctx, e.gradle)
		if err != nil {
			return err
		}
		unknown := survey.Strangers
		unknown.Add(changed)
		// A complete distribution or JDK that only the other tree has is useful in each state.
		if carry || e.kind == wire.BaselineComponentKindGradleDistribution || e.kind == wire.BaselineComponentKindGradleJdks {
			if err := survey.Carry(ctx, e.gradle); err != nil {
				return err
			}
		}
		to := filepath.Join(s.directory, stagingPrefix+randomName())
		if unknown.Total > 0 {
			to = filepath.Join(s.directory, keptPrefix+e.change, entry.Name())
			if err := os.MkdirAll(filepath.Dir(to), 0o700); err != nil {
				return unwritable(err)
			}
			for _, stranger := range unknown.Named {
				i.log("%s appeared during the change (%s). It is now beneath %s", plain(stranger.Path), stranger.Reason, to)
			}
		}
		// The rename is one step, so that a later survey never sees a tree that is partly deleted.
		if err := errors.Join(os.Rename(home, to), syncDirectory(s.directory)); err != nil {
			return unwritable(err)
		}
		if unknown.Total == 0 {
			// The next sweep removes what stays.
			_ = os.RemoveAll(to)
		}
	}
	return nil
}

func wrapped(err error) error {
	if err == nil {
		return nil
	}
	return unwritable(err)
}

// change runs a replacement. The caller holds the lock and the journal is durable. An index that the product rejects
// or a target that cannot move returns the machine to its old state, where saved is what the caller knows then.
func (i *invocation) change(ctx context.Context, s store, journal wire.BaselineJournal, root string,
	saved savedIndexAfter) (receipt wire.BaselineReceipt, err error) {
	err = run(ctx, i.replacing(s, journal, root, &receipt))
	var rejected *spoiled
	if errors.As(err, &rejected) {
		if undone := run(ctx, i.undoing(s, journal, saved)); undone != nil {
			return receipt, undone
		}
	}
	return receipt, err
}

func run(ctx context.Context, steps []step) error {
	for _, step := range steps {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err := step.run(ctx); err != nil {
			return err
		}
	}
	return nil
}

// replacing are the steps after the journal, in order. They complete the receipt while they run.
func (i *invocation) replacing(s store, journal wire.BaselineJournal, root string, receipt *wire.BaselineReceipt) []step {
	*receipt = journal.Receipt
	receipt.Restored = slices.Clone(receipt.Restored)
	var steps []step
	// The old targets move first. A file system that refuses one shows it while the index and the workspace are still the
	// old ones, and the product then reads the index beside the Gradle files that an empty machine has.
	for _, move := range journal.Moves {
		e := exchangeOf(journal, move)
		steps = append(steps, step{"the retirement of " + string(e.kind), func(ctx context.Context) error {
			if err := e.retire(ctx); err != nil {
				return &spoiled{wire.BaselineObservationStorageUnavailable,
					fmt.Sprintf("%s cannot move, as in a layer of a container image: %v", move.To, err)}
			}
			return nil
		}})
	}
	for _, index := range journal.Index {
		steps = append(steps,
			step{"the import of the index", func(ctx context.Context) error {
				return i.replaceIndex(ctx, s, root, *journal.GradleHome, index, receipt)
			}},
			step{"the retirement of the workspace", func(ctx context.Context) error { return i.retireWorkspace(ctx, journal.Workspace) }})
	}
	for _, move := range journal.Moves {
		e := exchangeOf(journal, move)
		steps = append(steps,
			step{"the placement of " + string(e.kind), func(ctx context.Context) error {
				if err := e.place(ctx); err != nil {
					return err
				}
				receipt.Restored = append(receipt.Restored,
					wire.NewBaselineRestored(move.Candidate.Blob, wire.BaselineRestoredTarget(move.To)))
				return nil
			}})
	}
	steps = append(steps, step{"the receipt", func(context.Context) error {
		if err := syncFiles(s.directory); err != nil {
			return unwritable(err)
		}
		return s.write(receiptName, *receipt)
	}})
	return append(steps, i.releasing(s, journal, true)...)
}

// releasing are the steps after the durable decision, in either direction.
func (i *invocation) releasing(s store, journal wire.BaselineJournal, carry bool) (steps []step) {
	for _, move := range journal.Moves {
		e := exchangeOf(journal, move)
		steps = append(steps, step{"the release of " + string(e.kind), func(ctx context.Context) error {
			return e.release(ctx, i, s, carry)
		}})
	}
	return append(steps, step{"the end of the journal", func(context.Context) error {
		// Every home has left it, so this directory is empty or absent.
		_ = os.Remove(*journal.Retired)
		return s.settle(journal.Staging)
	}})
}

// savedIndexAfter says what a return finds in the place of the saved index.
type savedIndexAfter int

const (
	// oldIndex: this process wrote the journal. It returns only before the product has written the new index, which takes
	// one step.
	oldIndex savedIndexAfter = iota
	// unknownIndex: an earlier process can have imported the new index. The old receipt does not describe that one.
	unknownIndex
)

// undoing are the steps that return to the old state. They are possible until the receipt is durable, and the old
// receipt still describes the result. The workspace of the checkout is created again from a saved index or without one.
func (i *invocation) undoing(s store, journal wire.BaselineJournal, saved savedIndexAfter) []step {
	steps := []step{{"the record of the return", func(context.Context) error {
		action := wire.BaselineJournalActionUndo
		returning := journal
		returning.Action = &action
		if saved == oldIndex {
			// A later process that finishes the return must not remove the saved index.
			returning.Index = []wire.BaselineMove{}
		}
		return s.write(journalName, returning)
	}}}
	for _, move := range slices.Backward(journal.Moves) {
		e := exchangeOf(journal, move)
		steps = append(steps, step{"the return of " + string(e.kind), e.giveBack})
	}
	if len(journal.Index) > 0 && saved == unknownIndex {
		steps = append(steps, step{"the removal of the new index", func(ctx context.Context) error {
			var retirement wire.BaselineRetirement
			// Any checkout can ask, because the request names the Gradle home of the change.
			directory := journal.Workspace
			if present, err := exists(directory); err != nil {
				return unwritable(err)
			} else if !present {
				directory = i.directory
			}
			if err := i.ask(ctx, &retirement, "discard", directory, *journal.GradleHome); err != nil {
				return err
			}
			return settledRetirement(retirement)
		}})
	}
	return append(steps, i.releasing(s, journal, false)...)
}

func (i *invocation) replaceIndex(ctx context.Context, s store, root, gradleHome string, index wire.BaselineMove,
	receipt *wire.BaselineReceipt) error {
	imported, err := i.importIndex(ctx, root, index, replacedSlot(gradleHome))
	if err != nil {
		return err
	}
	switch imported.Outcome {
	case wire.BaselineImportOutcomeInstalled:
		receipt.Donor = imported.Donor
		receipt.Restored = append(receipt.Restored, wire.NewBaselineRestored(index.Candidate.Blob, ""))
		return wrapped(syncFiles(s.directory))
	case wire.BaselineImportOutcomeBusy:
		return reject(StoreBusy, retryAdvice, "another command uses the index store: %s", imported.Detail)
	case wire.BaselineImportOutcomeRejected, wire.BaselineImportOutcomeDisplaced:
		return &spoiled{wire.BaselineObservationIndexRejected, imported.Detail}
	default:
		return reject(ProductRefused, reinstall, "the product answered the import outcome %q", imported.Outcome)
	}
}

// retireWorkspace makes the next workspace of the checkout a new one, because only a new one takes the saved index.
// The workspace of a checkout that is gone is not read again.
func (i *invocation) retireWorkspace(ctx context.Context, root string) error {
	present, err := exists(root)
	if err != nil || !present {
		return wrapped(err)
	}
	var retirement wire.BaselineRetirement
	if err := i.ask(ctx, &retirement, "retire", root); err != nil {
		return err
	}
	return settledRetirement(retirement)
}

func settledRetirement(retirement wire.BaselineRetirement) error {
	switch retirement.Outcome {
	case wire.BaselineRetirementOutcomeRetired:
		return nil
	case wire.BaselineRetirementOutcomeBusy:
		return reject(StoreBusy, retryAdvice, "the change of the baseline is not complete: %s", retirement.Detail)
	default:
		return reject(ProductRefused, reinstall, "the product answered the retirement outcome %q", retirement.Outcome)
	}
}

// resume completes an interrupted replacement in every mode, because its files are between two states. It goes forward
// while the new files are here, and otherwise it returns to the old state. The saved index and each target belong to the
// Gradle home of the change, so the product answers for that one.
func (i *invocation) resume(ctx context.Context, s store, journal wire.BaselineJournal, caller wire.BaselineWorkspace) error {
	first := *i
	first.gradleHome = *journal.GradleHome
	i = &first
	receipt, _, err := s.receipt()
	if err != nil {
		return err
	}
	root, readable, err := i.starter(ctx, journal, caller)
	if err != nil {
		return err
	}
	if err := i.unoccupied(ctx, journal, root); err != nil {
		return err
	}
	if actionOf(journal) == wire.BaselineJournalActionReplace && receipt.Id == journal.Receipt.Id {
		i.log("finishing the interrupted change to %s", journal.Receipt.Digest)
		return run(ctx, i.releasing(s, journal, true))
	}
	back := actionOf(journal) == wire.BaselineJournalActionUndo || !readable
	if !back {
		complete, err := whole(journal)
		if err != nil {
			return err
		}
		back = !complete
	}
	if !back {
		i.log("finishing the interrupted change to %s", journal.Receipt.Digest)
		_, err := i.change(ctx, s, journal, root, unknownIndex)
		var rejected *spoiled
		if errors.As(err, &rejected) {
			i.log("the interrupted change was undone: %v", rejected)
			return nil
		}
		return err
	}
	i.log("the interrupted change to %s cannot be finished; returning to the old state", journal.Receipt.Digest)
	return run(ctx, i.undoing(s, journal, unknownIndex))
}

// starter is the checkout that an interrupted change is for. The caller takes the place of one that is gone, and of one
// that the product cannot read. In the second case, the change returns to the old state.
func (i *invocation) starter(ctx context.Context, journal wire.BaselineJournal, caller wire.BaselineWorkspace) (
	root string, readable bool, err error) {
	present, err := exists(journal.Workspace)
	if err != nil {
		return "", false, unwritable(err)
	}
	if !present || journal.Workspace == caller.Root {
		return caller.Root, true, nil
	}
	first := *i
	first.directory = journal.Workspace
	described, err := first.describe(ctx)
	if ctx.Err() != nil {
		return "", false, ctx.Err()
	}
	if err != nil {
		i.log("%s, which started the change, cannot be read: %v", journal.Workspace, err)
		return caller.Root, false, nil
	}
	return described.Root, true, nil
}

// unoccupied looks again for the processes that use the Gradle home. The journal stops only Kast, so another project can
// have started a build since the interruption. The refusal keeps the journal, and a later command completes the change.
func (i *invocation) unoccupied(ctx context.Context, journal wire.BaselineJournal, root string) error {
	if len(journal.Moves) == 0 {
		return nil
	}
	var vacancy wire.BaselineVacancy
	if err := i.ask(ctx, &vacancy, "occupants", root, *journal.GradleHome); err != nil {
		return err
	}
	if found := inUse(vacancy.Users); found != nil {
		return reject(BaselineRefused, advice[found.observation], "%s: an interrupted change to %s is not complete: %s",
			found.observation, journal.Receipt.Digest, found.detail)
	}
	return nil
}
