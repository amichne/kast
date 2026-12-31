package frontend

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/amichne/kast/frontend/internal/baseline"
	"github.com/amichne/kast/frontend/internal/wire"
)

// access is the registry access that a person gives one machine.
var access = []string{wire.VariableBaselineHost + "=ghcr.io", wire.VariableBaselineUser + "=reader-of-packages",
	wire.VariableBaselineToken + "=secret-of-packages"}

// machine also names a baseline, which is no secret.
var machine = slices.Concat(access, []string{wire.VariableBaseline + "=ghcr.io/example/baseline:main"})

// clean fails the test when an environment, a request or a file holds a part of the access.
func clean(t *testing.T, name string, value any) {
	t.Helper()
	text := fmt.Sprintf("%#v", value)
	for _, part := range []string{wire.VariableBaselineHost, "reader-of-packages", "secret-of-packages"} {
		if strings.Contains(text, part) {
			t.Errorf("%s holds %q", name, part)
		}
	}
}

// watched replaces every effect of a process that can start a child, and records the environment of each child.
func watched(process Process, unset *[]string, environments map[string][]string) Process {
	process.Unset = func(name string) error { *unset = append(*unset, name); return nil }
	process.Exec = func(_ string, _ []string, environment []string) error {
		environments["exec"] = environment
		return errors.New("exec is recorded by the test")
	}
	process.Capture = func(_ context.Context, _, environment []string, _ io.Reader, out, _ io.Writer) (int, error) {
		environments["capture"] = environment
		_, err := io.WriteString(out, "{}")
		return 0, err
	}
	return process
}

func TestNoOrdinaryCommandPassesTheRegistryAccessOn(t *testing.T) {
	for _, arguments := range [][]string{{"status"}, {"query", "--name", "A"}, {"config", "show"}, {"workspace", "wait"},
		{"--internal-entrypoint=query", "hook", "session-start"}} {
		f := installed(t)
		var stdout bytes.Buffer
		unset, environments := []string{}, map[string][]string{}
		Run(watched(Process{Executable: filepath.Join(f.root, payloadPath), Arguments: arguments, Directory: f.root,
			Environment: append([]string{"HOME=" + f.root}, machine...), Stdin: strings.NewReader(""), Stdout: &stdout,
			Stderr: io.Discard, Signals: make(chan os.Signal), Terminal: func(stream any) bool { return stream == any(&stdout) },
		}, &unset, environments))
		if len(environments) != 1 {
			t.Fatalf("%v started %v", arguments, slices.Collect(maps.Keys(environments)))
		}
		for child, environment := range environments {
			clean(t, fmt.Sprintf("%v: the environment of the %s", arguments, child), environment)
			if !slices.Contains(environment, machine[len(access)]) {
				t.Errorf("%v: the %s lost the baseline reference", arguments, child)
			}
		}
		if want := []string{wire.VariableBaselineHost, wire.VariableBaselineUser, wire.VariableBaselineToken}; !slices.Equal(unset, want) {
			t.Errorf("%v left %v in this process", arguments, unset)
		}
	}
}

func TestTheCoordinatorNeverReceivesTheRegistryAccess(t *testing.T) {
	f := installed(t)
	f.serve(t, completes(t))
	if got := f.person(t, nil, nil, machine, "query", "--name", "A"); got.status != 0 {
		t.Fatalf("got %+v", got)
	}
	clean(t, "the request", <-f.requests)
}

func TestARecordNeverHoldsTheRegistryAccess(t *testing.T) {
	process, file, _, stderr := recorder(t, true, "find", "Name")
	unset := []string{}
	process.Environment = append(process.Environment, machine...)
	process.Unset = func(name string) error { unset = append(unset, name); return nil }
	record := process.Self
	process.Self = func(name string) (int, error) {
		// The child inherits this process, so the access must be gone before it starts.
		if len(unset) != len(access) {
			t.Errorf("the recorded child starts after %v left this process", unset)
		}
		return record(name)
	}
	if status := Run(process); status != 10 {
		t.Fatalf("status = %d: %s", status, stderr)
	}
	raw, err := os.ReadFile(file)
	if err != nil {
		t.Fatal(err)
	}
	clean(t, "the record", string(raw))
}

func TestOnlyABaselineCommandReceivesTheRegistryAccess(t *testing.T) {
	want, _ := baseline.TakeRegistry(access)
	for _, arguments := range [][]string{{"baseline", "plan"}, {"workspace", "prepare"}} {
		f := installed(t)
		unset, environments, called := []string{}, map[string][]string{}, false
		process := watched(Process{Executable: filepath.Join(f.root, payloadPath), Arguments: arguments, Directory: f.root,
			Environment: append([]string{"HOME=" + f.root}, machine...), Stdout: io.Discard, Stderr: io.Discard,
			Signals: make(chan os.Signal)}, &unset, environments)
		process.Baseline = func(ctx context.Context, product baseline.Product, registry baseline.Registry, _, _ string,
			environment, _ []string, _, _ io.Writer) error {
			called = true
			if registry != want {
				t.Errorf("%v received %v", arguments, registry)
			}
			clean(t, "the environment of the command", environment)
			_, err := product(ctx, []string{"ADDED=1"}, io.Discard, io.Discard, "--internal-baseline")
			return err
		}
		if status := Run(process); status != 0 || !called {
			t.Fatalf("%v: status %d, called %v", arguments, status, called)
		}
		clean(t, "the environment of the product", environments["capture"])
		if !slices.Contains(environments["capture"], "ADDED=1") {
			t.Errorf("%v: the product received %v", arguments, environments["capture"])
		}
	}
}

func TestTheHomebrewCommandHandsTheRegistryAccessToTheInstalledBuild(t *testing.T) {
	b := newBrewed(t)
	if err := os.MkdirAll(b.installation(), 0o700); err != nil {
		t.Fatal(err)
	}
	unset, environments := []string{}, map[string][]string{}
	given := append([]string{"HOME=" + b.home}, machine...)
	Run(watched(Process{Executable: b.command, Arguments: []string{"workspace", "prepare"}, Environment: given,
		Directory: b.home, Stdout: io.Discard, Stderr: io.Discard, Signals: make(chan os.Signal)}, &unset, environments))
	if !slices.Equal(environments["exec"], given) || len(unset) != 0 {
		t.Errorf("the installed build received %v after %v left", environments["exec"], unset)
	}
}
