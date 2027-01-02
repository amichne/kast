package frontend

import (
	"context"
	"errors"
	"io"
	"slices"
	"strings"
	"testing"
)

func TestJvmLaunchAdmitsUnicodeWithoutChangingTheCallersEnvironment(t *testing.T) {
	f := installed(t)
	const name = "Δ😀"
	for _, tc := range []struct {
		label, argument string
		supplied, want  []string
	}{
		{"no locale", name, nil, []string{"LC_CTYPE=C.UTF-8"}},
		{"empty locale", name, []string{"LC_CTYPE="}, []string{"LC_CTYPE=C.UTF-8"}},
		{"C precedence", name, []string{"LANG=en_US.UTF-8", "LC_ALL=C"}, []string{"LANG=en_US.UTF-8", "LC_ALL=C.UTF-8"}},
		{"POSIX", name, []string{"LANG=POSIX"}, []string{"LANG=POSIX", "LC_CTYPE=C.UTF-8"}},
		{"ctype precedence", name, []string{"LANG=C", "LC_CTYPE=C.UTF-8"}, []string{"LANG=C", "LC_CTYPE=C.UTF-8"}},
		{"user locale", name, []string{"LC_ALL=de_DE.UTF-8", "LC_CTYPE=C"}, []string{"LC_ALL=de_DE.UTF-8", "LC_CTYPE=C"}},
		{"ascii argument", "Order", []string{"LANG=C"}, []string{"LANG=C", "LC_CTYPE=C.UTF-8"}},
	} {
		t.Run(tc.label, func(t *testing.T) {
			before := append([]string{"HOME=" + f.root, "PATH=", "OTHER=value"}, tc.supplied...)
			supplied := slices.Clone(before)
			var argv, env []string
			p := Process{
				Executable: f.root + "/" + payloadPath, Directory: f.root, Arguments: []string{"query", "plan", "--name", tc.argument},
				Environment: supplied, Stdin: strings.NewReader(""), Stdout: io.Discard, Stderr: io.Discard,
				Exec: func(_ string, args, variables []string) error {
					argv, env = args, variables
					return errors.New("exec recorded")
				},
			}
			Run(p)
			if !slices.Equal(supplied, before) {
				t.Fatalf("caller variables changed: %v", supplied)
			}
			if !slices.Equal(env, append(slices.Clone(before[:3]), tc.want...)) || len(argv) < 4 || !slices.Equal(argv[len(argv)-4:], p.Arguments) {
				t.Fatalf("unexpected launch: argv=%q environment=%q", argv, env)
			}
		})
	}
}

func TestPresentedJvmCommandAlsoPreservesUnicode(t *testing.T) {
	f := installed(t)
	var captured []string
	capture := func(_ context.Context, _, env []string, _ io.Reader, _, _ io.Writer) (int, error) {
		captured = env
		return 0, nil
	}
	f.person(t, nil, capture, []string{"LC_CTYPE=POSIX"}, "workspace", "status", "--workspace", "café")
	if !slices.Equal(captured, []string{"HOME=" + f.root, "LC_CTYPE=C.UTF-8"}) {
		t.Fatalf("child environment: %q", captured)
	}
}

func TestUnicodeCoordinatorRequestKeepsCallerLocale(t *testing.T) {
	f := installed(t)
	f.serve(t, completes(t))
	args := []string{"query", "--name", "Δ😀"}
	got := f.person(t, nil, nil, []string{"LC_ALL=C"}, args...)
	if got.status != 0 || len(f.executed) != 0 {
		t.Fatalf("unexpected dispatch: %+v", got)
	}
	req := <-f.requests
	if req.Environment["LC_ALL"] != "C" || !slices.Equal(req.Arguments, args) {
		t.Fatalf("request changed: %v %v", req.Arguments, req.Environment)
	}
}
