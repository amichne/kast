package baseline

import (
	"context"
	"encoding/json/jsontext"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"

	"github.com/amichne/kast/frontend/internal/baseline/source"
	"github.com/amichne/kast/frontend/internal/wire"
)

// initialize writes the smallest policy. Everything that can be detected stays out of it, so it cannot become stale.
func (i *invocation) initialize(ctx context.Context, o options) error {
	workspace, err := i.describe(ctx)
	if err != nil {
		return err
	}
	policy := wire.NewBaselinePolicy(wire.BaselineSchemaVersion)
	if o.from != "" {
		reference, err := source.Parse(o.from)
		if err != nil {
			return reject(UsageRejected, usage, "%v", err)
		}
		if reference.Mutable() {
			return reject(BaselineRefused, advice[wire.BaselineObservationUnpinned],
				"%s: a directory in the policy needs a digest", wire.BaselineObservationUnpinned)
		}
		policy.Baseline = &o.from
		if !reference.Pinned() {
			trust := wire.BaselineTrustRegistry
			policy.Trust = &trust
		}
	}
	path := filepath.Join(workspace.Root, policyName)
	file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o644)
	if errors.Is(err, fs.ErrExist) {
		return reject(OutputUnfit, "Edit that file.", "%s exists already", path)
	}
	if err != nil {
		return unwritable(err)
	}
	err = json.MarshalWrite(file, policy, jsontext.WithIndent("  "))
	if err == nil {
		_, err = file.WriteString("\n")
	}
	if err = errors.Join(err, file.Close()); err != nil {
		return unwritable(err)
	}
	_, err = fmt.Fprintf(i.out, "Wrote %s\nGradle root: %s\nGradle: %s\nPlatform: %s\nGradle home: %s\nJava for Gradle: %s\n"+
		"Next: add the tasks of your usual build to \"prepare\" and one declaration to \"readiness\". Then publish from CI, "+
		"because a baseline that this computer makes can hold files of other projects: https://kast.michne.com/baselines\n",
		path, workspace.Root, first(workspace.GradleVersion, "no wrapper"), workspace.Platform, workspace.GradleHome,
		first(i.environment["JAVA_HOME"], workspace.JavaHome))
	return err
}
