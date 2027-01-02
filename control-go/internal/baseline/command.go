// Package baseline plans, restores and produces workspace baselines: the parts of a Gradle home and one saved index that
// let a new checkout start warm. Go moves the bytes and owns the commit. The installed product owns every fact and
// decision about compatibility, and answers them through Effects.Ask.
package baseline

import (
	"context"
	"encoding/json/jsontext"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"net/http"
	"path/filepath"
	"slices"
	"strings"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

// policyName is the file that a repository keeps at its Gradle root. The product reads it.
const policyName = "kast-baseline.json"

const (
	usage     = "Run `kast baseline --help`."
	reinstall = "Reinstall Kast, because its parts are from different builds."
)

// Effects are the only contacts with the machine.
type Effects struct {
	// Ask runs one private request of the installed product and returns its document.
	// Without a Gradle home, the product takes the one of its environment.
	Ask func(ctx context.Context, gradleHome string, arguments ...string) ([]byte, error)
	// Kast runs one public command of the installed product with additional variables, and returns its status.
	Kast func(ctx context.Context, variables []string, out io.Writer, arguments ...string) (int, error)
	// Run runs one program in a directory with additional variables, and returns its status.
	Run func(ctx context.Context, directory string, variables []string, out io.Writer, command ...string) (int, error)
	// Transport carries every request to a registry.
	Transport http.RoundTripper
	// Credential returns the user and secret for a registry host.
	Credential func(host string) (user, secret string, ok bool)
	// Pause waits, or returns early when ctx ends.
	Pause func(ctx context.Context, duration time.Duration)
	// Log accepts writes from parallel transfers.
	Log io.Writer
}

type invocation struct {
	effects Effects
	// caller is the directory that relative paths start from, and directory is in the checkout.
	caller, directory string
	// gradleHome is the one of an interrupted replacement while this command finishes it.
	gradleHome string
	// executable is the public command, which answers a readiness query.
	executable  string
	environment map[string]string
	out         io.Writer
	json        bool
}

func (i *invocation) log(format string, values ...any) {
	fmt.Fprintf(i.effects.Log, "kast: "+format+"\n", values...)
}

// Claims reports whether this package serves the arguments: every `kast baseline`, and `kast workspace prepare`.
func Claims(arguments []string) bool {
	return len(arguments) > 0 && arguments[0] == "baseline" ||
		len(arguments) > 1 && arguments[0] == "workspace" && arguments[1] == "prepare"
}

// option is one admitted flag. A flag without a value has the zero kind.
type options struct {
	mode, from, output, workspace string
	json, replace                 bool
}

type action struct {
	name, synopsis, summary string
	flags                   []string
	run                     func(i *invocation, ctx context.Context, o options) error
}

var actions = []action{
	{"init", "kast baseline init [--from REF]",
		"Write " + policyName + " at the Gradle root, and report the detected Gradle, platform and paths.",
		[]string{"--from"}, (*invocation).initialize},
	{"plan", "kast baseline plan [--from REF] [--baseline auto|required|off] [--replace] [--json]",
		"Report each component, whether it fits this machine, and why not. Nothing is downloaded or changed.",
		[]string{"--from", "--baseline", "--replace", "--json"}, (*invocation).showPlan},
	{"produce", "kast baseline produce --output DIR [--json]",
		"Prepare this checkout and write its baseline to a local OCI layout. Nothing is published.",
		[]string{"--output", "--json"}, (*invocation).produce},
	{"verify", "kast baseline verify [--from REF]",
		"Restore on a machine without a Kast workspace, build offline, and require that no restored library is indexed again.",
		[]string{"--from"}, (*invocation).verify},
}

var prepareAction = action{"prepare", "kast workspace prepare [--baseline auto|required|off] [--from REF] [--replace] [--json]",
	"Restore the baseline of this repository, then wait until the workspace answers. Run it again to resume.",
	[]string{"--from", "--baseline", "--replace", "--json"}, (*invocation).showPreparation}

func help(selected []action) string {
	var text strings.Builder
	text.WriteString("Usage: kast baseline ACTION [OPTION]...\n")
	text.WriteString("Start a new checkout from a Gradle home and an index that another machine prepared.\n")
	text.WriteString("Each action uses the current directory, or --workspace DIR.\n")
	for _, a := range selected {
		text.WriteString("  " + a.synopsis + "\n      " + a.summary + "\n")
	}
	text.WriteString("REF is REGISTRY/NAME@sha256:DIGEST, REGISTRY/NAME:TAG, or oci:DIRECTORY.\n")
	text.WriteString("Without --from, REF is " + wire.VariableBaseline + " or the \"baseline\" of " + policyName + ".\n")
	text.WriteString("auto starts cold when no baseline fits, required refuses, and off ignores it. " + wire.VariableBaselineMode + " sets the default.\n")
	text.WriteString("A damaged baseline is always refused.\n")
	text.WriteString("--replace changes a machine that holds another baseline. It keeps what Gradle downloaded and the data of other\n" +
		"projects, and it changes nothing when it finds a file of unknown origin or a process of another project.\n")
	text.WriteString("A private registry needs " + wire.VariableBaselineHost + " and " + wire.VariableBaselineToken + ". Only that host receives the token.\n")
	return text.String()
}

func asksHelp(argument string) bool { return argument == "--help" || argument == "-h" }

// Run performs one invocation that Claims admits.
func Run(ctx context.Context, effects Effects, executable, caller string, environment map[string]string, arguments []string,
	out io.Writer) error {
	selected := []action{prepareAction}
	rest := arguments[1:]
	if arguments[0] == "baseline" {
		selected = append(slices.Clone(actions), prepareAction)
	}
	if len(rest) == 0 || asksHelp(rest[0]) {
		_, err := io.WriteString(out, help(selected))
		return err
	}
	index := slices.IndexFunc(selected, func(a action) bool { return a.name == rest[0] })
	if index < 0 || (arguments[0] == "baseline" && rest[0] == prepareAction.name) {
		return reject(UsageRejected, usage, "unknown action %q", rest[0])
	}
	chosen := selected[index]
	if slices.ContainsFunc(rest[1:], asksHelp) {
		_, err := io.WriteString(out, help(selected[index:index+1]))
		return err
	}
	parsed, err := parse(chosen, rest[1:])
	if err != nil {
		return err
	}
	directory := caller
	if parsed.workspace != "" {
		directory = filepath.Join(caller, parsed.workspace)
		if filepath.IsAbs(parsed.workspace) {
			directory = filepath.Clean(parsed.workspace)
		}
	}
	return chosen.run(&invocation{effects: effects, caller: caller, directory: directory, executable: executable,
		environment: environment, out: out, json: parsed.json}, ctx, parsed)
}

// parse admits the flags of one action. A value follows its flag as the next argument or after an equals sign.
func parse(a action, arguments []string) (parsed options, err error) {
	seen := map[string]bool{}
	for index := 0; index < len(arguments); index++ {
		name, value, joined := strings.Cut(arguments[index], "=")
		if name != "--workspace" && !slices.Contains(a.flags, name) {
			if !strings.HasPrefix(name, "-") {
				// It can be a reference with a credential, so the message does not repeat it.
				return parsed, reject(UsageRejected, usage, "an argument has no option before it; a reference follows --from")
			}
			return parsed, reject(UsageRejected, usage, "unknown option %q", name)
		}
		if seen[name] {
			return parsed, reject(UsageRejected, usage, "%s is given twice", name)
		}
		seen[name] = true
		if name == "--json" || name == "--replace" {
			if joined {
				return parsed, reject(UsageRejected, usage, "%s takes no value", name)
			}
			parsed.json, parsed.replace = parsed.json || name == "--json", parsed.replace || name == "--replace"
			continue
		}
		if !joined && index+1 < len(arguments) {
			index++
			value = arguments[index]
		}
		if value == "" {
			return parsed, reject(UsageRejected, usage, "%s needs a value", name)
		}
		switch name {
		case "--baseline":
			parsed.mode = value
		case "--from":
			parsed.from = value
		case "--output":
			parsed.output = value
		case "--workspace":
			parsed.workspace = value
		}
	}
	return parsed, nil
}

// request combines the options with the machine's defaults. The policy follows, once the product has read it.
func (i *invocation) request(o options) (request, error) {
	mode := wire.BaselineMode(first(o.mode, i.environment[wire.VariableBaselineMode], string(wire.BaselineModeAuto)))
	switch mode {
	case wire.BaselineModeAuto, wire.BaselineModeRequired, wire.BaselineModeOff:
		if o.replace && mode == wire.BaselineModeOff {
			return request{}, reject(UsageRejected, usage, "--replace needs a baseline, and the mode is off")
		}
		return request{mode: mode, reference: first(o.from, i.environment[wire.VariableBaseline]), replace: o.replace}, nil
	default:
		return request{}, reject(UsageRejected, usage, "the mode %q is not auto, required or off", mode)
	}
}

func (r request) under(settings wire.BaselineSettings) request {
	if r.reference == "" {
		r.reference, r.fromPolicy = settings.Baseline, true
	}
	return r
}

func first(values ...string) string {
	for _, value := range values {
		if value != "" {
			return value
		}
	}
	return ""
}

func (i *invocation) showPlan(ctx context.Context, o options) error {
	r, err := i.request(o)
	if err != nil {
		return err
	}
	workspace, err := i.describe(ctx)
	if err != nil {
		return err
	}
	r = r.under(workspace.Settings)
	s := openStore(workspace.StoreRoot)
	if _, interrupted, err := s.journal(); err != nil {
		return err
	} else if interrupted {
		i.log("an interrupted restore is not complete; run `kast workspace prepare` first")
	}
	reused, found, err := reuse(s, r, workspace)
	plan := reused.plan
	if !found && err == nil {
		var seen observation
		seen, err = i.observe(ctx, r, workspace)
		plan = seen.plan
	}
	if plan.SchemaVersion == 0 {
		return err
	}
	// A plan is a report, so a refusal is part of its result.
	if i.json {
		return i.document(plan)
	}
	_, err = io.WriteString(i.out, describePlan(plan))
	return err
}

func (i *invocation) showPreparation(ctx context.Context, o options) error {
	r, err := i.request(o)
	if err != nil {
		return err
	}
	result, err := i.prepare(ctx, r)
	if i.json && result.SchemaVersion != 0 {
		// A refusal has a document also, because its plan names every reason.
		return errors.Join(i.document(result), err)
	}
	if err != nil {
		return err
	}
	_, err = fmt.Fprintf(i.out, "The workspace is ready.\nIndex: %s\nGradle home: %s\n"+
		"To use the same files in a shell: export GRADLE_USER_HOME=%s\n",
		indexText[result.Index], result.GradleHome, result.GradleHome)
	return err
}

func (i *invocation) document(value any) error {
	return json.MarshalWrite(i.out, value, jsontext.WithIndent("  "))
}

// report writes a plan for a person while a command continues.
func (i *invocation) report(plan wire.BaselinePlan) {
	_, _ = io.WriteString(i.effects.Log, describePlan(plan))
}
