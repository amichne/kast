package baseline

import (
	"context"
	"errors"
	"os"
	"slices"

	"github.com/amichne/kast/frontend/internal/baseline/source"
	"github.com/amichne/kast/frontend/internal/wire"
)

// settled is the baseline part of a preparation. A cold start has no receipt.
type settled struct {
	plan    wire.BaselinePlan
	receipt *wire.BaselineReceipt
	// replacedIndex tells that the workspace of this checkout gave its place to another index.
	replacedIndex bool
}

// restore finishes an interrupted commit, then reuses, restores or refuses. The lock covers the plan, so another
// restore cannot change what the plan saw. It also returns the machine as it was before this restore, because a wait
// for another one makes the caller's description old.
func (i *invocation) restore(ctx context.Context, r request, workspace wire.BaselineWorkspace) (
	settled, wire.BaselineWorkspace, error) {
	s := openStore(workspace.StoreRoot)
	release, waited, err := s.lock(ctx, i.effects.Log)
	if err != nil {
		return settled{}, workspace, err
	}
	defer release()
	finished, err := i.finish(ctx, s, r, workspace)
	if err != nil {
		return settled{}, workspace, err
	}
	if waited || finished {
		if workspace, err = i.describe(ctx); err != nil {
			return settled{}, workspace, err
		}
	}
	result, err := i.admitted(ctx, s, r, workspace)
	if result.replacedIndex {
		// The old workspace and the old index are gone, so the next workspace is the first one of this baseline.
		workspace.Prepared, workspace.Seedable = false, false
	}
	return result, workspace, err
}

// admitted reuses, restores or refuses. The caller holds the lock and no journal exists.
func (i *invocation) admitted(ctx context.Context, s store, r request, workspace wire.BaselineWorkspace) (settled, error) {
	if reused, found, err := reuse(s, r, workspace); found || err != nil {
		return reused, err
	}
	seen, err := i.observe(ctx, r, workspace)
	if err != nil {
		return settled{}, err
	}
	switch seen.plan.Decision {
	case wire.BaselineDecisionRestore, wire.BaselineDecisionReplace:
	case wire.BaselineDecisionReuse, wire.BaselineDecisionKeep:
		return settled{plan: seen.plan, receipt: seen.held}, nil
	case wire.BaselineDecisionCold, wire.BaselineDecisionRefuse:
		return settled{plan: seen.plan}, refused(seen.plan)
	}
	r = seen.request
	i.report(seen.plan)
	receipt, err := i.transfer(ctx, s, seen, workspace)
	if err != nil {
		failure, ok := observed(err)
		if !ok {
			return settled{plan: seen.plan}, err
		}
		plan := r.plan(failure.observation, failure.detail, seen.plan.Candidates)
		plan.Digest, plan.Change, plan.TransferBytes = seen.plan.Digest, seen.plan.Change, seen.plan.TransferBytes
		kept := settled{plan: plan}
		if plan.Decision == wire.BaselineDecisionKeep {
			kept.receipt = seen.held
		}
		return kept, refused(plan)
	}
	plan := r.resumed(receipt)
	_, sameIndex := seen.stays[wire.BaselineComponentKindWorkspaceIndex]
	return settled{plan, &receipt, r.replace && receipt.Donor != "" && !sameIndex}, refused(plan)
}

func (i *invocation) transfer(ctx context.Context, s store, seen observation, workspace wire.BaselineWorkspace) (
	receipt wire.BaselineReceipt, err error) {
	journal, err := i.stage(ctx, s, seen, workspace)
	if err != nil {
		return receipt, err
	}
	if seen.request.replace {
		if err := i.cleared(ctx, seen, journal, workspace); err != nil {
			return receipt, errors.Join(err, os.RemoveAll(journal.Staging))
		}
	}
	if err := syncFiles(s.directory); err != nil {
		return receipt, unwritable(err)
	}
	if err := s.write(journalName, journal); err != nil {
		return receipt, err
	}
	return i.commit(ctx, s, journal, workspace.Root)
}

// finish completes the commit of an earlier process, in every mode, and then deletes what other transfers left.
func (i *invocation) finish(ctx context.Context, s store, r request, workspace wire.BaselineWorkspace) (
	finished bool, err error) {
	journal, finished, err := s.journal()
	if err != nil || !finished {
		return false, errors.Join(err, s.sweep())
	}
	if actionOf(journal) != wire.BaselineJournalActionRestore {
		if err := i.resume(ctx, s, journal, workspace); err != nil {
			// The journal stays, and the next run needs the staged files that it names.
			return true, err
		}
		return true, s.sweep()
	}
	complete, err := whole(journal)
	if err != nil {
		return true, err
	}
	if !complete {
		i.log("the files of an interrupted restore are gone; starting again")
		return true, errors.Join(s.settle(journal.Staging), s.sweep())
	}
	root, err := i.owner(ctx, journal, r, workspace)
	if err != nil {
		return true, err
	}
	if root == "" {
		i.log("the interrupted restore cannot be finished for its checkout and is removed")
		return true, errors.Join(s.settle(journal.Staging), s.sweep())
	}
	i.log("finishing the interrupted restore of %s", journal.Receipt.Reference)
	_, err = i.commit(ctx, s, journal, root)
	var rejected *spoiled
	if errors.As(err, &rejected) {
		if r.mode != wire.BaselineModeOff {
			return true, refused(r.plan(rejected.observation, rejected.detail, nil))
		}
		i.log("the interrupted restore was removed: %v", rejected)
		err = nil
	}
	if err != nil {
		// The journal stays, and the next run needs the staged files that it names.
		return true, err
	}
	return true, s.sweep()
}

// owner is the checkout that an interrupted restore was for, or nothing when the restore is abandoned. Its index still
// belongs there, although another checkout finishes the work. Components that already moved are complete, so to abandon
// a restore loses no more than its report.
func (i *invocation) owner(ctx context.Context, journal wire.BaselineJournal, r request, caller wire.BaselineWorkspace) (
	string, error) {
	root, machine := caller.Root, caller.Machine
	if present, err := exists(journal.Workspace); err != nil {
		return "", unwritable(err)
	} else if present && journal.Workspace != caller.Root {
		first := *i
		first.directory = journal.Workspace
		described, err := first.describe(ctx)
		if err != nil && ctx.Err() == nil && r.mode == wire.BaselineModeOff {
			// That checkout is damaged, and this caller wants no baseline. Every other checkout waits for the journal.
			i.log("%s, which started the restore, cannot be read: %v", journal.Workspace, err)
			return "", nil
		}
		if err != nil {
			return "", err
		}
		root, machine = described.Root, described.Machine
	}
	if machine == journal.Receipt.Machine {
		return root, nil
	}
	// After an upgrade or a new wrapper, no process can finish the restore of its own checkout.
	if r.mode == wire.BaselineModeOff || root == caller.Root {
		return "", nil
	}
	return "", reject(StoreBusy, "Run `kast workspace prepare` in that checkout with the same GRADLE_USER_HOME, or add "+
		"`--baseline off` here to remove the interrupted restore.",
		"an interrupted restore for %s used another Kast, Gradle or Gradle home", journal.Workspace)
}

// reuse answers from the receipt alone, so a resume needs no network. A receipt applies to the same reference or digest
// on the same machine, while everything that it restored is still there. With --replace, a tag must be read again, and
// a partial restore is not enough.
func reuse(s store, r request, workspace wire.BaselineWorkspace) (settled, bool, error) {
	if r.mode == wire.BaselineModeOff || r.reference == "" {
		return settled{}, false, nil
	}
	receipt, found, err := s.receipt()
	if err != nil || !found || !r.names(receipt) || receipt.Machine != workspace.Machine ||
		r.replace && len(receipt.Rejected) > 0 {
		return settled{}, false, err
	}
	if receipt.Donor != "" && !workspace.Prepared && !workspace.Seedable {
		return settled{}, false, nil
	}
	for _, restored := range receipt.Restored {
		if restored.Target == "" {
			continue
		}
		if present, err := exists(restored.Target); !present || err != nil {
			return settled{}, false, err
		}
	}
	plan := r.resumed(receipt)
	return settled{plan: plan, receipt: &receipt}, true, refused(plan)
}

// names reports that the request asks for the baseline of this receipt. An invalid reference names none.
func (r request) names(receipt wire.BaselineReceipt) bool {
	reference, err := source.Parse(r.reference)
	if err != nil {
		return false
	}
	return reference.Digest() == receipt.Digest || receipt.Reference == r.reference && !(r.replace && reference.Digest() == "")
}

// resumed is the plan of a machine that holds this receipt. A partial restore satisfies only `auto`.
func (r request) resumed(receipt wire.BaselineReceipt) wire.BaselinePlan {
	var candidates []wire.BaselineCandidate
	for _, restored := range receipt.Restored {
		candidates = append(candidates, wire.NewBaselineCandidate(restored.Blob, []wire.BaselineComponentKind{},
			[]wire.BaselineRejection{}))
	}
	candidates = slices.Concat(candidates, receipt.Rejected)
	observed := wire.BaselineObservationAlreadyRestored
	if len(receipt.Rejected) > 0 && r.mode == wire.BaselineModeRequired {
		observed = wire.BaselineObservationPartlyCompatible
	}
	plan := r.plan(observed, summary(candidates), candidates)
	plan.Digest, plan.Source, plan.TransferBytes = &receipt.Digest, &receipt.Source, 0
	return plan
}

// prepare makes a workspace ready: restore, generated sources, then the wait for a settled Host.
func (i *invocation) prepare(ctx context.Context, r request) (wire.BaselinePreparation, error) {
	var none wire.BaselinePreparation
	before, err := i.describe(ctx)
	if err != nil {
		return none, err
	}
	r = r.under(before.Settings)
	baseline, before, err := i.restore(ctx, r, before)
	switch {
	case baseline.plan.SchemaVersion == 0:
	case baseline.plan.Observation == wire.BaselineObservationAnotherRestored && baseline.plan.Decision == wire.BaselineDecisionKeep:
		i.log("%s", keepLine(baseline.plan))
	default:
		i.report(baseline.plan)
	}
	if err != nil {
		if baseline.plan.SchemaVersion == 0 {
			return none, err
		}
		return wire.NewBaselinePreparation(wire.BaselineSchemaVersion, baseline.plan, wire.BaselineIndexUseNotRestored,
			wire.BaselinePreparationGradleHome(before.GradleHome), wire.BaselinePreparationJavaHome(before.JavaHome)), err
	}
	// Generated sources are never in a baseline. An earlier query can have opened the checkout without them.
	if err := i.gradle(ctx, before, before.Settings.Generate); err != nil {
		return none, err
	}
	if err := i.settleWorkspace(ctx, before); err != nil {
		return none, err
	}
	after, err := i.describe(ctx)
	if err != nil {
		return none, err
	}
	use := indexUse(baseline.receipt, before, after)
	// The first Host publishes the Java of its Gradle import, so only the description after the wait names it.
	result := wire.NewBaselinePreparation(wire.BaselineSchemaVersion, baseline.plan, use,
		wire.BaselinePreparationGradleHome(after.GradleHome), wire.BaselinePreparationJavaHome(after.JavaHome))
	if use == wire.BaselineIndexUseNotUsed {
		detail := "the workspace of " + after.Root + " did not start from the restored index"
		if r.mode == wire.BaselineModeRequired {
			return result, reject(IndexNotUsed, "Run `kast reset` for a new store, then run the same command again.", "%s", detail)
		}
		i.log("%s", detail)
	}
	return result, nil
}

// indexUse reads the workspace's own record. The first workspace after a restore must have the imported donor. A later
// one can start from the more recent index of an earlier workspace.
func indexUse(receipt *wire.BaselineReceipt, before, after wire.BaselineWorkspace) wire.BaselineIndexUse {
	switch {
	case receipt == nil || receipt.Donor == "":
		return wire.BaselineIndexUseNotRestored
	case after.SeededFrom == "":
		return wire.BaselineIndexUseNotUsed
	case after.SeededFrom == receipt.Donor || before.Prepared || before.Seedable:
		return wire.BaselineIndexUseUsed
	default:
		return wire.BaselineIndexUseNotUsed
	}
}
