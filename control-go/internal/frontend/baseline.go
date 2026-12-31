package frontend

import (
	"context"
	"errors"
	"io"
	"os"
	"slices"
	"strings"
	"syscall"

	"github.com/amichne/kast/frontend/internal/baseline"
)

// runBaseline performs a baseline command beside the signal wait. A signal stops its transfers and child processes.
// This process waits for it, because a restore that began to commit ends in a state that the next run continues.
func runBaseline(catalog *Catalog, installation string, parsed invocation, process Process,
	registry baseline.Registry) int {
	javaHome, err := catalog.runtimeHome(installation)
	if err != nil {
		diagnose(process.Stderr, "the Kast runtime is unavailable. Reinstall Kast.")
		return catalog.status("BOOTSTRAP")
	}
	product := func(ctx context.Context, variables []string, stdout, stderr io.Writer, arguments ...string) (int, error) {
		command := catalog.jvmCommand(installation, javaHome, process.Executable,
			invocation{entry: "management", arguments: arguments})
		child := process
		child.Environment = slices.Concat(process.Environment, variables)
		return process.Capture(ctx, command, child.jvmEnvironment(command), strings.NewReader(""), stdout, stderr)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	finished := make(chan error, 1)
	go func() {
		finished <- process.Baseline(ctx, product, registry, process.Executable, process.Directory, process.Environment,
			parsed.arguments, process.Stdout, process.Stderr)
	}()
	var interrupted os.Signal
	for {
		select {
		case err := <-finished:
			return baselineStatus(catalog, process.Stderr, err, interrupted)
		case signal := <-process.Signals:
			if interrupted == nil {
				interrupted = signal
				cancel()
			}
		}
	}
}

func baselineStatus(catalog *Catalog, stderr io.Writer, err error, interrupted os.Signal) int {
	var rejection *baseline.Rejection
	switch {
	case err == nil:
		return catalog.status("COMPLETE")
	case errors.Is(err, context.Canceled) && interrupted != nil:
		diagnose(stderr, "interrupted. Run the same command again to continue.")
		if interrupted == syscall.SIGTERM {
			return catalog.status("TERMINATED")
		}
		return catalog.status("INTERRUPTED")
	case !errors.As(err, &rejection):
		diagnose(stderr, err.Error())
		return catalog.status("RUNTIME")
	}
	diagnose(stderr, rejection.Error()+"\n"+rejection.Next)
	if rejection.Failure == baseline.UsageRejected {
		return catalog.status("INPUT")
	}
	return catalog.status("RUNTIME")
}
