package baseline

import (
	"context"
	"encoding/json/v2"
	"errors"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"time"

	"github.com/amichne/kast/frontend/internal/baseline/source"
	"github.com/amichne/kast/frontend/internal/wire"
)

// request is what one invocation asks for, after flags, environment and policy are combined.
type request struct {
	mode      wire.BaselineMode
	reference string
	// fromPolicy marks a reference that the repository chose, and not the person who runs the command.
	fromPolicy bool
	// replace allows another baseline to take the place of what this machine holds. Only --replace sets it.
	replace bool
}

// observation is what was learned about a baseline before the first write. Only a restorable one has an artifact.
type observation struct {
	plan     wire.BaselinePlan
	artifact *source.Artifact
	source   wire.BaselineSource
	// gradleVersion is part of two restored paths.
	gradleVersion string
	// request is the one that this observation answers. It replaces something only when something is in the way.
	request request
	// stays are the components whose content an earlier restore put here. Nothing is transferred or moved for them.
	stays map[wire.BaselineComponentKind]wire.BaselineRestored
	// held is the receipt of what this machine holds, and nil when nothing of it is left.
	held *wire.BaselineReceipt
}

// moving are the candidates that a restore must transfer.
func (o observation) moving() (candidates []wire.BaselineCandidate) {
	for _, candidate := range o.plan.Candidates {
		if _, stays := o.stays[candidate.Blob.Kind]; fits(candidate) && !stays {
			candidates = append(candidates, candidate)
		}
	}
	return candidates
}

// refused turns a refusal into the invocation's error.
func refused(plan wire.BaselinePlan) error {
	if plan.Decision != wire.BaselineDecisionRefuse {
		return nil
	}
	return reject(BaselineRefused, advice[plan.Observation], "%s: %s", plan.Observation, plan.Detail)
}

func (r request) plan(observed wire.BaselineObservation, detail string, candidates []wire.BaselineCandidate) wire.BaselinePlan {
	if candidates == nil {
		candidates = []wire.BaselineCandidate{}
	}
	decision := decide(r.mode, observed)
	if r.replace {
		decision = decideReplacement(r.mode, observed)
	}
	return wire.NewBaselinePlan(wire.BaselineSchemaVersion, r.mode, wire.BaselinePlanReference(r.reference),
		decision, observed, wire.BaselinePlanDetail(detail), transferBytes(candidates), candidates)
}

func fits(candidate wire.BaselineCandidate) bool { return len(candidate.Rejections) == 0 }

func transferBytes(candidates []wire.BaselineCandidate) (total int64) {
	for _, candidate := range candidates {
		if fits(candidate) {
			total += candidate.Blob.Bytes
		}
	}
	return total
}

// observe reads the reference and asks the product which components fit. It writes nothing that Kast or Gradle reads.
func (i *invocation) observe(ctx context.Context, r request, workspace wire.BaselineWorkspace) (observation, error) {
	held, err := openStore(workspace.StoreRoot).held(workspace)
	if err != nil {
		return observation{}, err
	}
	wanted := r.replace
	r.replace = wanted && (held != nil || workspace.Prepared || workspace.Seedable)
	only := func(observed wire.BaselineObservation, detail string) (observation, error) {
		return observation{plan: r.plan(observed, detail, nil), request: r, held: held}, nil
	}
	if r.mode == wire.BaselineModeOff {
		// An invalid text does not stop a start without a baseline. The plan omits it, because it can hold a credential.
		if _, err := source.Parse(r.reference); err != nil {
			r.reference = ""
		}
		return only(wire.BaselineObservationDisabled, "the mode is off")
	}
	if r.reference == "" {
		return only(wire.BaselineObservationNotConfigured, "neither an option nor "+policyName+" names a baseline")
	}
	reference, err := source.Parse(r.reference)
	if err != nil {
		return observation{}, reject(UsageRejected, usage, "%v", err)
	}
	// A person who names a directory chose its bytes. A repository that names one did not.
	if workspace.Settings.Trust != wire.BaselineTrustRegistry && !reference.Pinned() ||
		r.fromPolicy && reference.Mutable() {
		return only(wire.BaselineObservationUnpinned, "the reference has no digest, and the policy requires one")
	}
	another := func(digest string) (observation, error) {
		seen, err := only(wire.BaselineObservationAnotherRestored,
			"this machine holds the baseline "+held.Digest+", and the request names "+digest)
		seen.plan.Digest = &digest
		return seen, err
	}
	// A plain request never changes a restored state, so a digest in the reference needs no further reading.
	if digest := reference.Digest(); held != nil && !wanted && digest != "" && digest != held.Digest {
		return another(digest)
	}
	client := source.Client{Transport: i.effects.Transport, Credential: i.effects.Credential,
		Pause: func(duration time.Duration) { i.effects.Pause(ctx, duration) }}
	artifact, err := client.Open(ctx, reference, source.Variant{Platform: workspace.Platform, StoreRoot: workspace.StoreRoot})
	if err != nil {
		if spoiled, ok := observed(err); ok {
			return only(spoiled.observation, spoiled.detail)
		}
		return observation{}, err
	}
	digest := artifact.Digest()
	if held != nil && !wanted && digest != held.Digest {
		return another(digest)
	}
	assessment, err := i.assess(ctx, workspace, artifact.Config(), nil)
	if err != nil {
		return observation{}, err
	}
	switch assessment.Outcome {
	case wire.BaselineAssessmentOutcomeAssessed:
	case wire.BaselineAssessmentOutcomeUnsupportedVersion:
		return only(wire.BaselineObservationUnsupportedVersion, "another version of Kast wrote the baseline")
	case wire.BaselineAssessmentOutcomeManifestInvalid:
		return only(wire.BaselineObservationManifestInvalid, "the baseline manifest is invalid")
	default:
		return observation{}, reject(ProductRefused, reinstall, "the product answered the outcome %q", assessment.Outcome)
	}
	if detail := unmatched(assessment.Candidates, artifact.Layers()); detail != "" {
		return only(wire.BaselineObservationManifestInvalid, detail)
	}
	seen := observation{artifact: artifact, source: assessment.Source, gradleVersion: assessment.GradleVersion, held: held}
	if seen.stays, err = staying(held, workspace, assessment); err != nil {
		return observation{}, err
	}
	// What an earlier restore put here is not in the way, and with --replace nothing is.
	occupied := slices.ContainsFunc(assessment.Candidates, occupies)
	r.replace = wanted && occupied
	if free := slices.Sorted(maps.Keys(seen.stays)); occupied && (r.replace || len(free) > 0) {
		if r.replace {
			free = free[:0]
			for _, candidate := range assessment.Candidates {
				free = append(free, candidate.Blob.Kind)
			}
		}
		if assessment, err = i.assess(ctx, workspace, artifact.Config(), free); err != nil {
			return observation{}, err
		}
	}
	seen.request = r
	seen.plan = r.plan(verdict(assessment.Candidates), summary(assessment.Candidates), assessment.Candidates)
	if r.replace {
		if err := i.surveyed(ctx, &seen, workspace); err != nil {
			return observation{}, err
		}
	}
	seen.plan.TransferBytes = transferBytes(seen.moving())
	seen.plan.Digest, seen.plan.Source, seen.plan.BuildInputs = &digest, &assessment.Source, &assessment.BuildInputs
	seen.plan.GradleModel = &assessment.GradleModel
	return seen, nil
}

// occupies reports a candidate that only what this machine already holds prevents.
func occupies(candidate wire.BaselineCandidate) bool {
	return slices.ContainsFunc(candidate.Rejections, func(rejection wire.BaselineRejection) bool {
		return rejection.Reason == wire.BaselineMismatchTargetOccupied ||
			rejection.Reason == wire.BaselineMismatchWorkspaceExists ||
			rejection.Reason == wire.BaselineMismatchSnapshotOccupied
	})
}

// staying finds the components that an earlier restore put at the same place with the same content.
func staying(held *wire.BaselineReceipt, workspace wire.BaselineWorkspace, assessment wire.BaselineAssessment) (
	map[wire.BaselineComponentKind]wire.BaselineRestored, error) {
	stays := map[wire.BaselineComponentKind]wire.BaselineRestored{}
	if held == nil {
		return stays, nil
	}
	for _, candidate := range assessment.Candidates {
		blob, target := candidate.Blob, ""
		if blob.Kind != wire.BaselineComponentKindWorkspaceIndex {
			selected, err := selection(blob.Kind, assessment.GradleVersion)
			if err != nil {
				return nil, err
			}
			target = filepath.Join(workspace.GradleHome, filepath.FromSlash(selected.Root()))
		}
		for _, restored := range supplied(*held) {
			if restored.Blob.Kind != blob.Kind || restored.Blob.Content != blob.Content || restored.Target != target {
				continue
			}
			present := held.Machine == workspace.Machine && held.Donor != "" && (workspace.Prepared || workspace.Seedable)
			if target != "" {
				var err error
				if present, err = exists(target); err != nil {
					return nil, unwritable(err)
				}
			}
			if present {
				// The blob is the one of this baseline. Its compressed form can differ.
				stays[blob.Kind] = wire.NewBaselineRestored(blob, wire.BaselineRestoredTarget(target))
			}
		}
	}
	return stays, nil
}

func verdict(candidates []wire.BaselineCandidate) wire.BaselineObservation {
	switch rejected := len(slices.DeleteFunc(slices.Clone(candidates), fits)); rejected {
	case 0:
		return wire.BaselineObservationCompatible
	case len(candidates):
		return wire.BaselineObservationIncompatible
	default:
		return wire.BaselineObservationPartlyCompatible
	}
}

func summary(candidates []wire.BaselineCandidate) string {
	accepted := len(candidates) - len(slices.DeleteFunc(slices.Clone(candidates), fits))
	return strconv.Itoa(accepted) + " of " + strconv.Itoa(len(candidates)) + " components fit this machine"
}

// The product's own maximums. A manifest declares its sizes, and nothing else bounds what it declares.
const (
	maximumBlobBytes     = 16 << 30
	maximumExpandedBytes = 32 << 30
	maximumEntries       = 2_000_000
)

// unmatched compares the manifest with the layers that carry it. Both name each digest and size.
func unmatched(candidates []wire.BaselineCandidate, layers []wire.OciDescriptor) string {
	if len(candidates) != len(layers) {
		return "the baseline manifest and the artifact list different components"
	}
	var expanded, entries, compressed int64
	for _, candidate := range candidates {
		blob := candidate.Blob
		if !slices.ContainsFunc(layers, func(layer wire.OciDescriptor) bool {
			return layer.Digest == blob.Digest && layer.Size == blob.Bytes && layer.MediaType == mediaType(blob.Kind)
		}) {
			return string(blob.Kind) + " has no layer with its digest and size"
		}
		// Each term is bounded before the sum, so the sum cannot overflow.
		if blob.Bytes > maximumBlobBytes || blob.ExpandedBytes > maximumExpandedBytes || blob.Entries > maximumEntries {
			return string(blob.Kind) + " is larger than Kast accepts"
		}
		compressed, expanded, entries = compressed+blob.Bytes, expanded+blob.ExpandedBytes, entries+blob.Entries
	}
	if compressed > maximumBlobBytes || expanded > maximumExpandedBytes || entries > maximumEntries {
		return "the baseline is larger than Kast accepts"
	}
	return ""
}

// assess gives the manifest to the product, which owns every decision about compatibility.
// It counts the target of each free component as absent.
func (i *invocation) assess(ctx context.Context, workspace wire.BaselineWorkspace, config []byte,
	free []wire.BaselineComponentKind) (wire.BaselineAssessment, error) {
	var assessment wire.BaselineAssessment
	var kinds []string
	for _, kind := range free {
		kinds = append(kinds, string(kind))
	}
	err := i.askAbout(ctx, config, &assessment, "assess", workspace.Root, kinds...)
	return assessment, err
}

// askAbout passes one document to the product by a private file, and decodes the answer.
func (i *invocation) askAbout(ctx context.Context, document []byte, answer any, action, workspace string,
	more ...string) error {
	file, err := os.CreateTemp("", "kast-baseline-*.json")
	if err != nil {
		return unwritable(err)
	}
	defer os.Remove(file.Name())
	_, err = file.Write(document)
	if err = errors.Join(err, file.Close()); err != nil {
		return unwritable(err)
	}
	return i.ask(ctx, answer, append([]string{action, workspace, file.Name()}, more...)...)
}

func (i *invocation) ask(ctx context.Context, answer any, arguments ...string) error {
	raw, err := i.effects.Ask(ctx, i.gradleHome, arguments...)
	if err != nil {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return reject(ProductRefused, "Correct the cause above, then run the same command again.",
			"the installed Kast did not answer %s: %v", arguments[0], err)
	}
	if err := json.Unmarshal(raw, answer); err != nil {
		return reject(ProductRefused, reinstall, "the installed Kast answered an unreadable document for %s: %v", arguments[0], err)
	}
	return nil
}

func (i *invocation) describe(ctx context.Context) (wire.BaselineWorkspace, error) {
	var workspace wire.BaselineWorkspace
	err := i.ask(ctx, &workspace, "describe", i.directory)
	return workspace, err
}
