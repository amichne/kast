package baseline

import (
	"fmt"
	"strconv"
	"strings"
	"unicode"

	"github.com/amichne/kast/frontend/internal/wire"
)

var decisionText = map[wire.BaselineDecision]string{
	wire.BaselineDecisionRestore: "restore",
	wire.BaselineDecisionReuse:   "reuse the restored baseline",
	wire.BaselineDecisionCold:    "start without a baseline",
	wire.BaselineDecisionRefuse:  "refuse",
}

var indexText = map[wire.BaselineIndexUse]string{
	wire.BaselineIndexUseUsed:        "the workspace started from a saved index",
	wire.BaselineIndexUseNotUsed:     "the workspace did not start from the restored index",
	wire.BaselineIndexUseNotRestored: "no index was restored",
}

var buildInputText = map[wire.BaselineBuildInputs]string{
	wire.BaselineBuildInputsCurrent: "the Gradle build files are those of the baseline",
	wire.BaselineBuildInputsChanged: "the Gradle build files differ from the baseline, so Gradle can need a download",
	wire.BaselineBuildInputsUnknown: "the Gradle build files could not be compared",
}

// describePlan is the text form of a plan. It names every reason, as the JSON form does.
func describePlan(plan wire.BaselinePlan) string {
	var text strings.Builder
	reference := first(plan.Reference, "none")
	if strings.ContainsFunc(reference, unicode.IsControl) {
		reference = strconv.Quote(reference)
	}
	fmt.Fprintf(&text, "Baseline: %s\n", reference)
	fmt.Fprintf(&text, "Decision: %s (%s: %s)\n", decisionText[plan.Decision], plan.Observation, plan.Detail)
	if plan.Source != nil {
		fmt.Fprintf(&text, "Source: %s at %s\n", plan.Source.Repository, plan.Source.Revision)
	}
	if plan.Digest != nil {
		fmt.Fprintf(&text, "Digest: %s\n", *plan.Digest)
	}
	if plan.BuildInputs != nil {
		fmt.Fprintf(&text, "Build: %s\n", buildInputText[*plan.BuildInputs])
	}
	if plan.GradleModel != nil && *plan.GradleModel {
		text.WriteString("Gradle model: included; the first start skips the import only for the files that it read\n")
	}
	for _, candidate := range plan.Candidates {
		state := "fits"
		if !fits(candidate) {
			state = "rejected"
		}
		fmt.Fprintf(&text, "  %-9s %-22s %10s, %s on disk\n", state, candidate.Blob.Kind, size(candidate.Blob.Bytes),
			size(candidate.Blob.ExpandedBytes))
		for _, rejection := range candidate.Rejections {
			fmt.Fprintf(&text, "            %s: the baseline has %s; here is %s\n", rejection.Reason, rejection.Baseline, rejection.Local)
		}
	}
	if plan.TransferBytes > 0 {
		fmt.Fprintf(&text, "Transfer: %s\n", size(plan.TransferBytes))
	}
	if plan.Decision == wire.BaselineDecisionRefuse {
		fmt.Fprintf(&text, "Next: %s\n", advice[plan.Observation])
	}
	return text.String()
}

func size(bytes int64) string {
	switch {
	case bytes >= 1<<30:
		return fmt.Sprintf("%.2f GiB", float64(bytes)/(1<<30))
	case bytes >= 1<<20:
		return fmt.Sprintf("%.1f MiB", float64(bytes)/(1<<20))
	default:
		return fmt.Sprintf("%d KiB", (bytes+1023)>>10)
	}
}
