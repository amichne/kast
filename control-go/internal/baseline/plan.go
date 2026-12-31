package baseline

import (
	"context"
	"encoding/json/v2"
	"errors"
	"os"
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
}

// observation is what was learned about a baseline before the first write. Only a restorable one has an artifact.
type observation struct {
	plan     wire.BaselinePlan
	artifact *source.Artifact
	source   wire.BaselineSource
	// gradleVersion is part of two restored paths.
	gradleVersion string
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
	return wire.NewBaselinePlan(wire.BaselineSchemaVersion, r.mode, wire.BaselinePlanReference(r.reference),
		decide(r.mode, observed), observed, wire.BaselinePlanDetail(detail), transferBytes(candidates), candidates)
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
	only := func(observed wire.BaselineObservation, detail string) (observation, error) {
		return observation{plan: r.plan(observed, detail, nil)}, nil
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
	client := source.Client{Transport: i.effects.Transport, Credential: i.effects.Credential,
		Pause: func(duration time.Duration) { i.effects.Pause(ctx, duration) }}
	artifact, err := client.Open(ctx, reference, source.Variant{Platform: workspace.Platform, StoreRoot: workspace.StoreRoot})
	if err != nil {
		if spoiled, ok := observed(err); ok {
			return only(spoiled.observation, spoiled.detail)
		}
		return observation{}, err
	}
	assessment, err := i.assess(ctx, workspace, artifact.Config())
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
	plan := r.plan(verdict(assessment.Candidates), summary(assessment.Candidates), assessment.Candidates)
	digest := artifact.Digest()
	plan.Digest, plan.Source, plan.BuildInputs = &digest, &assessment.Source, &assessment.BuildInputs
	plan.GradleModel = &assessment.GradleModel
	return observation{plan, artifact, assessment.Source, assessment.GradleVersion}, nil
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
func (i *invocation) assess(ctx context.Context, workspace wire.BaselineWorkspace, config []byte) (wire.BaselineAssessment, error) {
	var assessment wire.BaselineAssessment
	err := i.askAbout(ctx, config, &assessment, "assess", workspace.Root)
	return assessment, err
}

// askAbout passes one document to the product by a private file, and decodes the answer.
func (i *invocation) askAbout(ctx context.Context, document []byte, answer any, action, workspace string) error {
	file, err := os.CreateTemp("", "kast-baseline-*.json")
	if err != nil {
		return unwritable(err)
	}
	defer os.Remove(file.Name())
	_, err = file.Write(document)
	if err = errors.Join(err, file.Close()); err != nil {
		return unwritable(err)
	}
	return i.ask(ctx, answer, action, workspace, file.Name())
}

func (i *invocation) ask(ctx context.Context, answer any, arguments ...string) error {
	raw, err := i.effects.Ask(ctx, arguments...)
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
