package frontend

import (
	"bytes"
	"context"
	"errors"
	"io"
	"os"
	"slices"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/amichne/kast/frontend/internal/install"
)

const completedDocument = `{"type":"complete","items":[{"name":"A"}]}`

func completes(t *testing.T) func(context.Context, *websocket.Conn, invocationRequest) {
	return func(ctx context.Context, conn *websocket.Conn, _ invocationRequest) {
		send(t, ctx, conn, completed(0, completedDocument))
	}
}

func installed(t *testing.T) *fixture {
	t.Helper()
	f := newFixture(t)
	touchFrontend(t, f)
	f.receipt(t, "/runtimes/abc")
	return f
}

// person runs one invocation whose standard output alone is a terminal.
func (f *fixture) person(t *testing.T, signals <-chan os.Signal, capture Capture, environment []string,
	arguments ...string) outcome {
	t.Helper()
	var stdout, stderr bytes.Buffer
	status := Run(Process{
		Executable:  f.root + "/" + payloadPath,
		Arguments:   arguments,
		Environment: append([]string{"HOME=" + f.root}, environment...),
		Directory:   f.root,
		Stdin:       strings.NewReader(""),
		Stdout:      &stdout,
		Stderr:      &stderr,
		Signals:     signals,
		Terminal:    func(stream any) bool { return stream == any(&stdout) },
		Capture:     capture,
		Exec: func(_ string, argv []string, _ []string) error {
			f.executed = append(f.executed, argv)
			return errors.New("exec is recorded by the fixture")
		},
	})
	return outcome{status, stdout.String(), stderr.String()}
}

func TestAPersonReadsAnOutlineAndEveryNamedFormatStaysExact(t *testing.T) {
	outline := "type: complete\nitems:\n  - name: A\n"
	for name, test := range map[string]struct {
		environment, arguments []string
		want                   string
	}{
		"person":     {nil, []string{"query", "--name", "A"}, outline},
		"json":       {nil, []string{"query", "--json"}, completedDocument + "\n"},
		"projection": {nil, []string{"query", "--jq", "."}, completedDocument + "\n"},
	} {
		t.Run(name, func(t *testing.T) {
			f := installed(t)
			f.serve(t, completes(t))
			if got := f.person(t, nil, nil, test.environment, test.arguments...); got.status != 0 || got.stdout != test.want {
				t.Errorf("got %+v want %q", got, test.want)
			}
		})
	}
}

func TestAPipeReceivesTheExactDocument(t *testing.T) {
	f := installed(t)
	f.serve(t, completes(t))
	if got := f.run(t, "", nil, "query"); got.stdout != completedDocument+"\n" {
		t.Errorf("got %q", got.stdout)
	}
}

func TestAPersonsJvmCommandKeepsItsStatusAndRendersItsStreams(t *testing.T) {
	f := installed(t)
	var ran []string
	capture := func(_ context.Context, argv, _ []string, _ io.Reader, stdout, stderr io.Writer) (int, error) {
		ran = argv
		io.WriteString(stderr, `{"stage":"SHUTDOWN","outcome":"STARTED"}`+"\n")
		io.WriteString(stdout, `{"failure":"INVALID_COMMAND","cause":null}`+"\n")
		return 7, nil
	}
	got := f.person(t, nil, capture, nil, "workspace", "status")
	want := outcome{7, "failure: INVALID_COMMAND\ncause: none\n", "kast: stage: SHUTDOWN, outcome: STARTED\n"}
	if got != want {
		t.Errorf("got %+v want %+v", got, want)
	}
	if len(f.executed) != 0 || !slices.Equal(ran[len(ran)-2:], []string{"workspace", "status"}) {
		t.Errorf("executed %v, ran %v", f.executed, ran)
	}
}

func TestOnlyCommandsThatKeepTheInstallationRunAsAChild(t *testing.T) {
	unexpected := func(_ context.Context, argv, _ []string, _ io.Reader, _, _ io.Writer) (int, error) {
		t.Errorf("unexpected child %v", argv)
		return 0, nil
	}
	for _, arguments := range [][]string{
		{"hook", "session-start"}, {"--internal-entrypoint=daemon"},
		{"--internal-entrypoint=service", "run"}, {"status", "--json"},
	} {
		f := installed(t)
		f.person(t, nil, unexpected, nil, arguments...)
		if len(f.executed) != 1 {
			t.Errorf("%v was not executed", arguments)
		}
	}
}

func (f *fixture) lifecycle(t *testing.T, signals <-chan os.Signal, process Process, arguments ...string) outcome {
	t.Helper()
	var stdout, stderr bytes.Buffer
	process.Executable, process.Arguments = f.root+"/"+payloadPath, arguments
	process.Environment, process.Directory = []string{"HOME=" + f.root}, f.root
	process.Stdin, process.Stdout, process.Stderr, process.Signals = strings.NewReader(""), &stdout, &stderr, signals
	return outcome{Run(process), stdout.String(), stderr.String()}
}

func TestAnUpgradeRunsHereAndMapsItsFailuresToPublishedStatuses(t *testing.T) {
	for _, test := range []struct {
		err  error
		want int
	}{
		{nil, 0}, {&install.Rejection{Failure: install.UsageRejected}, inputStatus},
		{&install.Rejection{Failure: install.PinnedBuild, Next: "next action"}, runtimeStatus},
		{errors.New("other"), runtimeStatus},
	} {
		f := installed(t)
		var got []string
		result := f.lifecycle(t, nil, Process{Upgrade: func(_ context.Context, home, _ string, arguments []string,
			_, _ io.Writer) error {
			got = append([]string{home}, arguments...)
			return test.err
		}}, "upgrade", "--channel", "stable")
		if result.status != test.want || !slices.Equal(got, []string{f.root, "--channel", "stable"}) {
			t.Errorf("%v: status %d, arguments %v", test.err, result.status, got)
		}
	}
}

func TestAnInterruptedUpgradeIsAwaited(t *testing.T) {
	f := installed(t)
	signals, ended := make(chan os.Signal, 2), false
	result := f.lifecycle(t, signals, Process{Upgrade: func(ctx context.Context, _, _ string, _ []string, _, _ io.Writer) error {
		signals <- syscall.SIGINT
		<-ctx.Done()
		signals <- syscall.SIGINT
		time.Sleep(50 * time.Millisecond)
		ended = true
		return nil
	}}, "upgrade")
	if !ended || result.status != interruptedStatus || strings.Count(result.stderr, "stopping safely") != 1 {
		t.Errorf("ended %v, %+v", ended, result)
	}
}

func TestAnInstallWithABuildSelectorActivatesHereAndOtherModesOnlyDownload(t *testing.T) {
	for _, test := range []struct {
		arguments []string
		activates bool
	}{
		{[]string{"install", "--channel", "preview"}, true}, {[]string{"install", "--version=1.2.3"}, true},
		{[]string{"install", "--json"}, true}, {[]string{"install", "--commit", "abc", "--dry-run"}, false},
		{[]string{"install", "--json", "--local-artifact", "skill"}, true},
		{[]string{"install", "--channel", "skill", "--json", "--dry-run"}, false},
		{[]string{"install", "--download-only"}, false},
	} {
		f := installed(t)
		var activated, downloaded []string
		record := func(into *[]string) func(context.Context, string, string, []string, io.Writer, io.Writer) error {
			return func(_ context.Context, _, _ string, arguments []string, _, _ io.Writer) error {
				*into = arguments
				return &install.Rejection{Failure: install.UsageRejected}
			}
		}
		result := f.lifecycle(t, nil, Process{Activate: record(&activated), Install: record(&downloaded)}, test.arguments...)
		got, other := downloaded, activated
		if test.activates {
			got, other = activated, downloaded
		}
		if !slices.Equal(got, test.arguments[1:]) || other != nil || result.status != inputStatus {
			t.Errorf("%v: activated %v, downloaded %v, %+v", test.arguments, activated, downloaded, result)
		}
	}
}

func TestAnUninstallSettlesHostsThroughTheInstalledEntry(t *testing.T) {
	for _, test := range []struct {
		status    int
		document  string
		capture   error
		want      int
		wantError string
	}{
		{0, `{"type":"STOPPED"}`, nil, 0, ""},
		{1, `{"type":"REJECTED","failure":"BUSY"}`, nil, runtimeStatus, "busy"},
		{1, `{"type":"INCOMPLETE","failure":"SHUTDOWN_FAILED","hosts":[{"type":"STOPPED","workspace":"/a"},` +
			`{"type":"REJECTED","workspace":"/b","failure":"SHUTDOWN_FAILED"}]}`, nil, runtimeStatus,
			"shutdown failed for /b"},
		{9, "", nil, runtimeStatus, "status 9"},
		{0, "", errors.New("no java"), runtimeStatus, "no java"},
	} {
		f := installed(t)
		var ran []string
		result := f.lifecycle(t, nil, Process{
			Uninstall: func(_ string, _ []string, _ io.Writer, settle func() error) error { return settle() },
			Capture: func(_ context.Context, argv, _ []string, _ io.Reader, stdout, _ io.Writer) (int, error) {
				ran = argv
				io.WriteString(stdout, test.document)
				return test.status, test.capture
			},
		}, "uninstall")
		if result.status != test.want || !strings.Contains(result.stderr, test.wantError) ||
			!slices.Equal(ran[len(ran)-4:], []string{"stop", "--all", "--json", "--for-removal"}) {
			t.Errorf("%+v, ran %v", result, ran)
		}
	}
	f := newFixture(t)
	result := f.lifecycle(t, nil, Process{
		Uninstall: func(_ string, _ []string, _ io.Writer, settle func() error) error { return settle() },
	}, "uninstall")
	if result.status != runtimeStatus || !strings.Contains(result.stderr, "unavailable") {
		t.Errorf("%+v", result)
	}
}

func TestASignalEndsAChildAndOwnsTheStatus(t *testing.T) {
	f := installed(t)
	signals, started := make(chan os.Signal, 1), make(chan struct{})
	ended := make(chan struct{})
	capture := func(ctx context.Context, _, _ []string, _ io.Reader, _, _ io.Writer) (int, error) {
		close(started)
		<-ctx.Done()
		close(ended)
		return 1, nil
	}
	go func() {
		<-started
		signals <- syscall.SIGTERM
	}()
	if got := f.person(t, signals, capture, nil, "status"); got.status != terminatedStatus {
		t.Errorf("got %+v", got)
	}
	select {
	case <-ended:
	case <-time.After(time.Second):
		t.Error("the child was not cancelled")
	}
}

func TestANativeChildReportsItsExactStatusAndSignal(t *testing.T) {
	for script, want := range map[string]int{"exit 3": 3, "kill -TERM $$": 143, "exit 0": 0} {
		got, err := RunChild(context.Background(), []string{"/bin/sh", "-c", script}, nil, strings.NewReader(""), io.Discard,
			io.Discard)
		if err != nil || got != want {
			t.Errorf("%s: got %d, %v", script, got, err)
		}
	}
	if _, err := RunChild(context.Background(), []string{"/nonexistent"}, nil, nil, io.Discard, io.Discard); err == nil {
		t.Error("an absent program was reported as a status")
	}
}

func TestProgressFollowsTheSelectedWorkspace(t *testing.T) {
	for want, arguments := range map[string][]string{
		"/at":      {"query"},
		"/at/sub":  {"query", "--workspace", "sub"},
		"/else":    {"query", "--workspace=/else"},
		"/at/last": {"workspace", "wait", "--workspace", "last"},
	} {
		if got := workspaceDirectory("/at", arguments); got != want {
			t.Errorf("%v: got %q want %q", arguments, got, want)
		}
	}
}

// The export publishes with a native no-replace rename. Exercise the terminal child and process replacement.
func TestSkillExportDeclaresNativeAccess(t *testing.T) {
	for name, test := range map[string]struct {
		arguments []string
		terminal  bool
	}{
		"pipe":                  {[]string{"install", "skill", "--output", "path with spaces", "--json"}, false},
		"terminal":              {[]string{"install", "skill"}, true},
		"options before target": {[]string{"install", "--output", "elsewhere", "skill"}, false},
		"inline output":         {[]string{"install", "--output=elsewhere", "skill"}, false},
		"output named skill":    {[]string{"install", "--output", "skill", "skill"}, false},
		"end of options":        {[]string{"install", "--", "skill"}, false},
		"root separator":        {[]string{"--", "install", "skill"}, false},
		"root and options":      {[]string{"--", "install", "skill", "--output", "dir", "--json"}, false},
		"JSON before target":    {[]string{"install", "--json", "skill"}, false},
		"JSON after target":     {[]string{"install", "--output", "dir", "skill", "--json"}, false},
		"inline and JSON":       {[]string{"install", "--json", "--output=dir", "skill"}, false},
		"JSON and separator":    {[]string{"install", "--json", "--output", "dir", "--", "skill"}, false},
	} {
		t.Run(name, func(t *testing.T) {
			f := installed(t)
			var commands [][]string
			if test.terminal {
				capture := func(_ context.Context, argv, _ []string, _ io.Reader, _, _ io.Writer) (int, error) {
					commands = append(commands, argv)
					return 0, nil
				}
				got := f.person(t, nil, capture, nil, test.arguments...)
				if got.status != 0 || len(f.executed) != 0 {
					t.Fatalf("unexpected terminal result %+v, exec %v", got, f.executed)
				}
			} else {
				f.run(t, "", nil, test.arguments...)
				commands = f.executed
			}
			if len(commands) != 1 {
				t.Fatalf("expected one JVM command, got %v", commands)
			}
			argv := commands[0]
			access := slices.Index(argv, "--enable-native-access=ALL-UNNAMED")
			if access < 1 || access >= slices.Index(argv, "-cp") {
				t.Errorf("native access missing from JVM options: %v", argv)
			}
			want := append([]string{"--internal-entrypoint=management"}, test.arguments...)
			if len(argv) < len(want) || !slices.Equal(argv[len(argv)-len(want):], want) {
				t.Errorf("skill arguments changed: %v", argv)
			}
		})
	}
}

func TestOtherJvmCommandsKeepTheirNativeAccessPolicy(t *testing.T) {
	for _, arguments := range [][]string{
		{"status", "--json"}, {"install", "--help"}, {"workspace", "skill"},
		{"install", "--output", "skill"}, {"install", "other", "--output", "skill"},
		{"install", "--", "other"}, {"install", "--output=skill"}, {"install"},
		{"--", "install", "--output", "skill"}, {"install", "skill", "--help"},
		{"install", "skill", "other"}, {"install", "skill", "--output"},
		{"install", "skill", "--dry-run"}, {"install", "skill", "--", "other"},
		{"--internal-entrypoint=daemon", "install", "skill"},
	} {
		f := installed(t)
		f.run(t, "", nil, arguments...)
		if len(f.executed) != 1 || slices.Contains(f.executed[0], "--enable-native-access=ALL-UNNAMED") {
			t.Errorf("%v: unexpected JVM command %v", arguments, f.executed)
		}
	}
}
