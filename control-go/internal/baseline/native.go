package baseline

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os/exec"
	"slices"
	"strings"
	"syscall"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

// Product runs one management command of the installed Kast as a child with additional variables.
type Product func(ctx context.Context, variables []string, stdout, stderr io.Writer, arguments ...string) (int, error)

const (
	// privateEntry is the product's request for facts and decisions about a baseline.
	privateEntry = "--internal-baseline"
	// maximumAnswer bounds one document of the product.
	maximumAnswer = 4 << 20
	// childGrace is how long a stopped child may still hold its output.
	childGrace = 5 * time.Second
)

// registryVariables give a command its access to one registry. A repository's policy can name any registry, so only the
// host that they name receives the token.
var registryVariables = []string{wire.VariableBaselineHost, wire.VariableBaselineUser, wire.VariableBaselineToken}

// Registry is the access that the environment of this command gives. It has no text form, so no message can show it.
type Registry struct{ host, user, token string }

// TakeRegistry moves the access out of an environment and returns the rest, which every child can inherit. A build, the
// product and an agent need no registry.
func TakeRegistry(environment []string) (Registry, []string) {
	taken := map[string]string{}
	rest := slices.DeleteFunc(slices.Clone(environment), func(variable string) bool {
		name, value, _ := strings.Cut(variable, "=")
		if !slices.Contains(registryVariables, name) {
			return false
		}
		taken[name] = value
		return true
	})
	return Registry{taken[wire.VariableBaselineHost], taken[wire.VariableBaselineUser], taken[wire.VariableBaselineToken]}, rest
}

// ForgetRegistry removes the access from this process, for each child that inherits the environment of the process.
func ForgetRegistry(unset func(name string) error) error {
	var failures []error
	for _, name := range registryVariables {
		failures = append(failures, unset(name))
	}
	return errors.Join(failures...)
}

func (Registry) String() string { return "registry access" }

// GoString keeps the token out of %#v.
func (r Registry) GoString() string { return r.String() }

// credential admits the access.
func (r Registry) credential() (func(host string) (user, secret string, ok bool), error) {
	if r.token != "" && r.host == "" {
		return nil, reject(UsageRejected, "Set "+wire.VariableBaselineHost+" to the registry that the token is for, such as ghcr.io.",
			"%s is set without %s", wire.VariableBaselineToken, wire.VariableBaselineHost)
	}
	return func(asked string) (string, string, bool) {
		if r.token == "" || !strings.EqualFold(asked, r.host) {
			return "", "", false
		}
		return first(r.user, "token"), r.token, true
	}, nil
}

// Native performs one invocation on this machine. The environment holds no registry access: TakeRegistry took it.
func Native(ctx context.Context, product Product, registry Registry, executable, directory string,
	environment, arguments []string, out, log io.Writer) error {
	variables := make(map[string]string, len(environment))
	for _, variable := range environment {
		name, value, _ := strings.Cut(variable, "=")
		variables[name] = value
	}
	credential, err := registry.credential()
	if err != nil {
		return err
	}
	effects := Effects{
		Ask: func(ctx context.Context, gradleHome string, arguments ...string) ([]byte, error) {
			return ask(ctx, product, log, gradleHome, arguments)
		},
		Kast: func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error) {
			return product(ctx, variables, out, log, arguments...)
		},
		Run: func(ctx context.Context, directory string, added []string, out io.Writer, command ...string) (int, error) {
			child := exec.CommandContext(ctx, command[0], command[1:]...)
			child.Dir, child.Env, child.Stdout, child.Stderr = directory, slices.Concat(environment, added), out, log
			child.Cancel = func() error { return child.Process.Signal(syscall.SIGTERM) }
			child.WaitDelay = childGrace
			err := child.Run()
			var exit *exec.ExitError
			if errors.As(err, &exit) {
				return exit.ExitCode(), nil
			}
			return 0, err
		},
		Transport:  http.DefaultTransport,
		Credential: credential,
		Pause: func(ctx context.Context, duration time.Duration) {
			select {
			case <-ctx.Done():
			case <-time.After(duration):
			}
		},
		Log: log,
	}
	return Run(ctx, effects, executable, directory, variables, arguments, out)
}

// ask shows what the product said only when it gave no answer, because its progress lines are for other commands.
func ask(ctx context.Context, product Product, log io.Writer, gradleHome string, arguments []string) ([]byte, error) {
	var answer, said bytes.Buffer
	var variables []string
	if gradleHome != "" {
		variables = []string{"GRADLE_USER_HOME=" + gradleHome}
	}
	status, err := product(ctx, variables, &answer, &said, append([]string{privateEntry}, arguments...)...)
	if err == nil && status == 0 && answer.Len() <= maximumAnswer {
		return answer.Bytes(), nil
	}
	_, _ = log.Write(said.Bytes())
	if err == nil {
		err = fmt.Errorf("status %d", status)
	}
	return nil, err
}
