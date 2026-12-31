package baseline

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os/exec"
	"strings"
	"syscall"
	"time"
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

// The credential of one registry. Only the host that the reference names receives it.
const (
	userVariable  = "KAST_BASELINE_USER"
	tokenVariable = "KAST_BASELINE_TOKEN"
)

// Native performs one invocation on this machine.
func Native(ctx context.Context, product Product, executable, directory string, environment, arguments []string,
	out, log io.Writer) error {
	variables := make(map[string]string, len(environment))
	for _, variable := range environment {
		name, value, _ := strings.Cut(variable, "=")
		variables[name] = value
	}
	effects := Effects{
		Ask: func(ctx context.Context, arguments ...string) ([]byte, error) {
			return ask(ctx, product, log, arguments)
		},
		Kast: func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error) {
			return product(ctx, variables, out, log, arguments...)
		},
		Run: func(ctx context.Context, directory string, added []string, out io.Writer, command ...string) (int, error) {
			child := exec.CommandContext(ctx, command[0], command[1:]...)
			child.Dir, child.Env, child.Stdout, child.Stderr = directory, append(environment[:len(environment):len(environment)], added...), out, log
			child.Cancel = func() error { return child.Process.Signal(syscall.SIGTERM) }
			child.WaitDelay = childGrace
			err := child.Run()
			var exit *exec.ExitError
			if errors.As(err, &exit) {
				return exit.ExitCode(), nil
			}
			return 0, err
		},
		Transport: http.DefaultTransport,
		Credential: func(string) (user, secret string, ok bool) {
			secret = variables[tokenVariable]
			return first(variables[userVariable], "token"), secret, secret != ""
		},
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
func ask(ctx context.Context, product Product, log io.Writer, arguments []string) ([]byte, error) {
	var answer, said bytes.Buffer
	status, err := product(ctx, nil, &answer, &said, append([]string{privateEntry}, arguments...)...)
	if err == nil && status == 0 && answer.Len() <= maximumAnswer {
		return answer.Bytes(), nil
	}
	_, _ = log.Write(said.Bytes())
	if err == nil {
		err = fmt.Errorf("status %d", status)
	}
	return nil, err
}
