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
	wire.BaselineDecisionReplace: "replace what this machine holds",
	wire.BaselineDecisionKeep:    "keep what this machine holds",
	wire.BaselineDecisionReuse:   "reuse the restored baseline",
	wire.BaselineDecisionCold:    "start without a baseline",
	wire.BaselineDecisionRefuse:  "refuse",
}

// obstacleText says why no baseline of the build can work, and what a person can do.
var obstacleText = map[wire.BaselineObstacle]struct{ cause, next string }{
	wire.BaselineObstacleKotlinNative: {
		"the build has a Kotlin/Native target, and a baseline cannot hold the Kotlin/Native distribution",
		"Use no baseline for this build, or remove its Kotlin/Native targets.",
	},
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

// keepLine is the one line of a plain command on a machine that holds another baseline.
func keepLine(plan wire.BaselinePlan) string {
	return plan.Detail + "; the machine stays as it is. To change it, run `kast workspace prepare --replace`."
}

var userText = map[wire.BaselineUserKind]string{
	wire.BaselineUserKindHost:         "Kast Host",
	wire.BaselineUserKindGradleDaemon: "Gradle daemon",
}

func describeChange(text *strings.Builder, change wire.BaselineChange) {
	fmt.Fprintf(text, "Held: %s\n", first(change.Held, "files and an index without a receipt"))
	for _, kind := range change.Stays {
		fmt.Fprintf(text, "  stays     %s\n", kind)
	}
	fmt.Fprintf(text, "Kept: %d downloaded entries, %s, unless the new baseline supplies them\n", change.Kept.Entries,
		size(change.Kept.Bytes))
	fmt.Fprintf(text, "Discarded: %d entries, %s, that the new baseline replaces or Gradle makes again\n",
		change.Discarded.Entries, size(change.Discarded.Bytes))
	if change.Unknown.Total > 0 {
		fmt.Fprintf(text, "Unknown: %d files. The first %d are:\n", change.Unknown.Total, len(change.Unknown.Paths))
	}
	for _, unknown := range change.Unknown.Paths {
		fmt.Fprintf(text, "  %s: %s\n", plain(unknown.Path), unknown.Reason)
	}
	for _, user := range change.Users {
		fmt.Fprintf(text, "In use: %s for %s: %s\n", userText[user.Kind], plain(user.Project), user.Detail)
	}
}

// plain quotes a text that could drive the terminal.
func plain(text string) string {
	if strings.ContainsFunc(text, unicode.IsControl) {
		return strconv.Quote(text)
	}
	return text
}

// describePlan is the text form of a plan. It names every reason, as the JSON form does.
func describePlan(plan wire.BaselinePlan) string {
	var text strings.Builder
	fmt.Fprintf(&text, "Baseline: %s\n", plain(first(plan.Reference, "none")))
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
	if plan.Change != nil {
		describeChange(&text, *plan.Change)
	}
	if plan.TransferBytes > 0 || plan.Change != nil {
		fmt.Fprintf(&text, "Transfer: %s\n", size(plan.TransferBytes))
	}
	if plan.Decision == wire.BaselineDecisionRefuse || plan.Decision == wire.BaselineDecisionKeep {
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
