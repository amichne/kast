package baseline

import (
	"context"
	"path/filepath"
	"strconv"

	"github.com/amichne/kast/frontend/internal/wire"
)

// gradle runs the tasks that the repository's policy names, with its own wrapper and the Gradle home of the workspace.
// No task is no build.
func (i *invocation) gradle(ctx context.Context, workspace wire.BaselineWorkspace, tasks []string) error {
	if len(tasks) == 0 {
		return nil
	}
	return i.wrapper(ctx, workspace, append([]string{"--console=plain"}, tasks...)...)
}

func (i *invocation) wrapper(ctx context.Context, workspace wire.BaselineWorkspace, arguments ...string) error {
	variables := []string{"GRADLE_USER_HOME=" + workspace.GradleHome}
	// The caller's Java wins, because a build can need a release that Kast does not ship.
	if i.environment["JAVA_HOME"] == "" {
		variables = append(variables, "JAVA_HOME="+workspace.JavaHome)
	}
	command := append([]string{filepath.Join(workspace.Root, "gradlew")}, arguments...)
	status, err := i.effects.Run(ctx, workspace.Root, variables, i.effects.Log, command...)
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if err != nil {
		return reject(BuildFailed, "Add the Gradle wrapper, or correct its file mode.", "%s did not start: %v", command[0], err)
	}
	if status != 0 {
		return reject(BuildFailed, "Correct the build, then run the same command again.", "Gradle ended with status %d", status)
	}
	return nil
}

// settleWorkspace waits until the workspace's Host has imported and indexed the build.
func (i *invocation) settleWorkspace(ctx context.Context, workspace wire.BaselineWorkspace) error {
	return i.kast(ctx, workspace, "workspace", "wait", "--workspace", workspace.Root)
}

func (i *invocation) kast(ctx context.Context, workspace wire.BaselineWorkspace, arguments ...string) error {
	var variables []string
	if heap := workspace.Settings.HostHeapMib; heap > 0 && i.environment[heapVariable] == "" {
		variables = append(variables, heapVariable+"="+strconv.Itoa(heap))
	}
	status, err := i.effects.Kast(ctx, variables, i.effects.Log, arguments...)
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if err == nil && status == 0 {
		return nil
	}
	return reject(ProductRefused, "Correct the cause above, then run the same command again.",
		"`kast %s %s` ended with status %d", arguments[0], arguments[1], status)
}
