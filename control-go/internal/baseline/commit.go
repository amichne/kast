package baseline

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"syscall"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

func randomName() string {
	var name [16]byte
	// crypto/rand.Read never fails: it ends the process instead.
	_, _ = rand.Read(name[:])
	return hex.EncodeToString(name[:])
}

// importAttempts bounds the wait for a command that holds the index store, half a second each.
const importAttempts = 20

// commit makes the staged components visible, or finishes what an earlier process began. The caller holds the lock and
// the journal is durable. Every step accepts its own completed result, so a journal needs no record of progress. Only
// a rejected index undoes the commit: it is imported first, and nothing else has changed by then.
func (i *invocation) commit(ctx context.Context, s store, journal wire.BaselineJournal, root string) (
	receipt wire.BaselineReceipt, err error) {
	if actionOf(journal) == wire.BaselineJournalActionReplace {
		return i.change(ctx, s, journal, root, oldIndex)
	}
	receipt = journal.Receipt
	receipt.Restored = slices.Clone(receipt.Restored)
	lost := map[wire.BaselineComponentKind]bool{}
	drop := func(candidate wire.BaselineCandidate, reason wire.BaselineMismatch, wanted, local string) {
		lost[candidate.Blob.Kind] = true
		rejections := []wire.BaselineRejection{
			wire.NewBaselineRejection(reason, wire.BaselineRejectionBaseline(wanted), wire.BaselineRejectionLocal(local))}
		receipt.Rejected = append(receipt.Rejected,
			wire.NewBaselineCandidate(candidate.Blob, candidate.Requires, rejections))
	}
	unmet := func(candidate wire.BaselineCandidate) bool {
		for _, required := range candidate.Requires {
			if lost[required] {
				drop(candidate, wire.BaselineMismatchRequirementUnmet, string(required), "rejected")
				return true
			}
		}
		return false
	}
	// Another process can have made a target since the plan. The index is not useful without those files.
	var pending []wire.BaselineMove
	for _, move := range journal.Moves {
		staged, err := exists(move.From)
		if err != nil {
			return receipt, unwritable(err)
		}
		occupied, err := exists(move.To)
		if err != nil {
			return receipt, unwritable(err)
		}
		switch {
		case unmet(move.Candidate):
		case staged && occupied:
			drop(move.Candidate, wire.BaselineMismatchTargetOccupied, absentPath, move.To)
		default:
			pending = append(pending, move)
		}
	}
	for _, index := range journal.Index {
		if unmet(index.Candidate) {
			continue
		}
		imported, err := i.importIndex(ctx, root, index, freeSlot())
		if err != nil {
			return receipt, err
		}
		switch imported.Outcome {
		case wire.BaselineImportOutcomeInstalled:
			// The product's own record of the import survives a power loss, so its files must also.
			if err := syncFiles(s.directory); err != nil {
				return receipt, unwritable(err)
			}
			receipt.Donor = imported.Donor
			receipt.Restored = append(receipt.Restored, wire.NewBaselineRestored(index.Candidate.Blob, ""))
		case wire.BaselineImportOutcomeDisplaced:
			drop(index.Candidate, wire.BaselineMismatch(imported.Detail), "no saved index", "present")
		case wire.BaselineImportOutcomeBusy:
			return receipt, reject(StoreBusy, retryAdvice, "another command uses the index store: %s", imported.Detail)
		case wire.BaselineImportOutcomeRejected:
			// The journal goes first. Staging without a journal is garbage, but a journal without staging looks complete.
			if err := s.settle(journal.Staging); err != nil {
				return receipt, err
			}
			return receipt, &spoiled{wire.BaselineObservationIndexRejected, imported.Detail}
		default:
			return receipt, reject(ProductRefused, reinstall, "the product answered the import outcome %q", imported.Outcome)
		}
	}
	for _, move := range pending {
		if unmet(move.Candidate) {
			continue
		}
		occupied, err := place(move)
		if err != nil {
			return receipt, unwritable(err)
		}
		if occupied {
			drop(move.Candidate, wire.BaselineMismatchTargetOccupied, absentPath, move.To)
			continue
		}
		receipt.Restored = append(receipt.Restored,
			wire.NewBaselineRestored(move.Candidate.Blob, wire.BaselineRestoredTarget(move.To)))
	}
	// A move can lose its target after the import. The saved index stays usable, but it is not a complete restore.
	receipt.Restored = slices.DeleteFunc(receipt.Restored, func(restored wire.BaselineRestored) bool {
		// Without an entry in the journal, the index is the one of an earlier restore, and it stays.
		if len(lost) == 0 || len(journal.Index) == 0 || restored.Blob.Kind != wire.BaselineComponentKindWorkspaceIndex {
			return false
		}
		receipt.Donor = ""
		return unmet(journal.Index[0].Candidate)
	})
	if err := syncFiles(s.directory); err != nil {
		return receipt, unwritable(err)
	}
	if err := s.write(receiptName, receipt); err != nil {
		return receipt, err
	}
	return receipt, s.settle(journal.Staging)
}

// whole reports that the index is staged, and that each other component is staged or at its target. Someone can have
// deleted them since. At the target of a replacement, only a begun exchange proves that the component is the new one.
func whole(journal wire.BaselineJournal) (bool, error) {
	for _, index := range journal.Index {
		if staged, err := exists(index.From); err != nil || !staged {
			return false, err
		}
	}
	for _, move := range journal.Moves {
		staged, err := exists(move.From)
		if err != nil {
			return false, unwritable(err)
		}
		placed, err := exists(move.To)
		if err == nil && placed && actionOf(journal) == wire.BaselineJournalActionReplace {
			placed, err = exchangeOf(journal, move).began()
		}
		if err != nil {
			return false, unwritable(err)
		}
		if !staged && !placed {
			return false, nil
		}
	}
	return true, nil
}

const absentPath = "an absent path"

// place completes one move. A staged component that is absent was moved by an earlier process.
func place(move wire.BaselineMove) (occupied bool, err error) {
	staged, err := exists(move.From)
	if err != nil || !staged {
		return false, err
	}
	parent := filepath.Dir(move.To)
	if err := os.MkdirAll(parent, 0o700); err != nil {
		return false, err
	}
	err = moveNew(move.From, move.To)
	if errors.Is(err, syscall.EINVAL) || errors.Is(err, syscall.ENOSYS) || errors.Is(err, syscall.ENOTSUP) {
		// Some file systems have no such rename. This one can replace an empty directory, which holds nothing.
		err = syscall.Rename(move.From, move.To)
	}
	if errors.Is(err, fs.ErrExist) || errors.Is(err, syscall.ENOTEMPTY) || errors.Is(err, syscall.ENOTDIR) {
		return true, nil
	}
	if err != nil {
		return false, err
	}
	return false, syncDirectory(parent)
}

// settle ends a commit. The journal is durably gone before its staging directory.
func (s store) settle(staging string) error {
	if err := s.remove(journalName); err != nil {
		return err
	}
	// The next sweep removes what stays.
	_ = os.RemoveAll(staging)
	return nil
}

// savedIndexPlace is where an import puts the index, as the operands of its request.
type savedIndexPlace []string

// freeSlot is the slot of the Gradle home that the checkout uses, while nothing is there.
func freeSlot() savedIndexPlace { return savedIndexPlace{"keep"} }

// replacedSlot is the slot of this Gradle home, in place of what it holds.
func replacedSlot(gradleHome string) savedIndexPlace { return savedIndexPlace{"replace", gradleHome} }

func (i *invocation) importIndex(ctx context.Context, root string, index wire.BaselineMove, place savedIndexPlace) (imported wire.BaselineImport, err error) {
	for attempt := 1; ; attempt++ {
		imported = wire.BaselineImport{}
		arguments := append([]string{"import", root, index.From,
			strconv.FormatInt(index.Candidate.Blob.ExpandedBytes, 10)}, place...)
		if err := i.ask(ctx, &imported, arguments...); err != nil {
			return imported, err
		}
		if imported.Outcome != wire.BaselineImportOutcomeBusy || attempt == importAttempts {
			return imported, nil
		}
		i.effects.Pause(ctx, 500*time.Millisecond)
	}
}
