package frontend

import (
	"bytes"
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// brewed is one home whose `kast` comes from the Homebrew formula. Served names each lifecycle command that this
// process runs itself, and executed each replacement of the process.
type brewed struct {
	home, command string
	served        []string
	executed      [][]string
	recorded      int
}

func newBrewed(t *testing.T) *brewed {
	t.Helper()
	root, err := filepath.EvalSymlinks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	keg := filepath.Join(root, "brew", "Cellar", "kast", "1.0.0", "bin", "kast")
	b := &brewed{home: filepath.Join(root, "home"), command: filepath.Join(root, "brew", "bin", "kast")}
	for _, directory := range []string{filepath.Dir(keg), filepath.Dir(b.command), b.home} {
		if err := os.MkdirAll(directory, 0o700); err != nil {
			t.Fatal(err)
		}
	}
	if err := errors.Join(os.WriteFile(keg, nil, 0o700), os.Symlink(keg, b.command)); err != nil {
		t.Fatal(err)
	}
	return b
}

func (b *brewed) installation() string {
	return filepath.Join(b.home, ".local", "share", "kast", "installation")
}

func (b *brewed) run(arguments ...string) outcome {
	b.served, b.executed = nil, nil
	var stdout, stderr bytes.Buffer
	serve := func(name string) func(context.Context, string, string, []string, io.Writer, io.Writer) error {
		return func(_ context.Context, _, _ string, arguments []string, _, _ io.Writer) error {
			b.served = append(b.served, strings.Join(append([]string{name}, arguments...), " "))
			return nil
		}
	}
	status := Run(Process{
		Executable: b.command, Arguments: arguments, Environment: []string{"HOME=" + b.home}, Directory: b.home,
		Stdin: strings.NewReader(""), Stdout: &stdout, Stderr: &stderr, Signals: make(chan os.Signal),
		Exec: func(path string, argv []string, _ []string) error {
			b.executed = append(b.executed, append([]string{path}, argv...))
			return errors.New("exec is recorded by the fixture")
		},
		Self:     func(string) (int, error) { b.recorded++; return 0, nil },
		Activate: serve("activate"), Install: serve("plan"), Upgrade: serve("upgrade"),
		Reset: func(string, []string, io.Writer) error {
			b.served = append(b.served, "reset")
			return nil
		},
		Uninstall: func(string, []string, io.Writer, func() error) error {
			b.served = append(b.served, "uninstall")
			return nil
		},
	})
	return outcome{status, stdout.String(), stderr.String()}
}

// The installed executable records the command. A record here too would count the command twice.
func TestTheHomebrewCommandLeavesTheRecordToTheInstalledBuild(t *testing.T) {
	b := newBrewed(t)
	if err := os.MkdirAll(filepath.Join(b.home, filepath.FromSlash(recordsPath)), 0o700); err != nil {
		t.Fatal(err)
	}
	b.run("find", "Name")
	if b.recorded != 0 {
		t.Fatalf("the Homebrew command recorded %d times", b.recorded)
	}
}

func TestTheHomebrewCommandNamesTheNextStepUntilABuildIsInstalled(t *testing.T) {
	b := newBrewed(t)
	for _, arguments := range [][]string{{}, {"--help"}, {"-h"}} {
		if got := b.run(arguments...); got.status != 0 || !strings.Contains(got.stdout, "  kast install  ") {
			t.Errorf("%v: %+v", arguments, got)
		}
	}
	for _, arguments := range [][]string{{"find", "Name"}, {"status"}, {"agent", "install"}, {"--version"}} {
		if got := b.run(arguments...); got.status != bootstrapStatus || got.stdout != "" ||
			!strings.Contains(got.stderr, "Run `kast install`.") {
			t.Errorf("%v: %+v", arguments, got)
		}
	}
	if len(b.executed) != 0 {
		t.Errorf("executed %v", b.executed)
	}
}

func TestTheHomebrewCommandOwnsTheLifecycleAndStartsTheInstalledBuildForTheRest(t *testing.T) {
	b := newBrewed(t)
	if err := os.MkdirAll(b.installation(), 0o700); err != nil {
		t.Fatal(err)
	}
	for vector, served := range map[string]string{
		"install": "activate", "install --channel preview": "activate --channel preview", "install --dry-run": "plan --dry-run",
		"upgrade --repair": "upgrade --repair", "reset --yes": "reset", "uninstall": "uninstall",
	} {
		if got := b.run(strings.Fields(vector)...); got.status != 0 || !slices.Equal(b.served, []string{served}) ||
			len(b.executed) != 0 || strings.Contains(got.stdout, "brew uninstall kast") != (vector == "uninstall") {
			t.Errorf("%s: %+v served %v executed %v", vector, got, b.served, b.executed)
		}
	}
	installed := filepath.Join(b.installation(), payloadPath)
	named := "-Dkast.command=" + b.command
	for _, arguments := range [][]string{{"find", "Name"}, {"agent", "install"}, {"install", "skill"}, {"status", "--json"},
		{"--internal-entrypoint=query", "hook", "session-start"}, {"--version"}} {
		want := append([]string{installed, installed, named}, arguments...)
		if b.run(arguments...); len(b.served) != 0 || len(b.executed) != 1 || !slices.Equal(b.executed[0], want) {
			t.Errorf("%v: served %v executed %v", arguments, b.served, b.executed)
		}
	}
	// The published root help matches its exact vector only.
	if b.run("--help"); len(b.executed) != 1 || !slices.Equal(b.executed[0], []string{installed, installed, "--help"}) {
		t.Errorf("help executed %v", b.executed)
	}
}
