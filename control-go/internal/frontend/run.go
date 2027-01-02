package frontend

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/amichne/kast/frontend/internal/agent"
	"github.com/amichne/kast/frontend/internal/baseline"
	"github.com/amichne/kast/frontend/internal/install"
	"github.com/amichne/kast/frontend/internal/reset"
	"github.com/amichne/kast/frontend/internal/terminal"
	"github.com/amichne/kast/frontend/internal/wire"
)

// Process is the caller's process state, passed explicitly so tests control every effect.
type Process struct {
	Executable  string
	Arguments   []string
	Environment []string
	Directory   string
	Stdin       io.Reader
	Stdout      io.Writer
	Stderr      io.Writer
	// Signals delivers SIGINT or SIGTERM; the first terminal event owns the status.
	Signals <-chan os.Signal
	// Exec replaces this process with the JVM entry; it returns only on failure.
	Exec func(path string, argv []string, environment []string) error
	// Name is the process name this process started under.
	Name string
	// Self runs this same executable and its arguments as a child under another name.
	Self func(name string) (int, error)
	// Capture runs the JVM entry as a child whose output this process presents.
	Capture Capture
	// Terminal reports whether a person reads a stream.
	Terminal func(stream any) bool
	// Reset performs `kast reset` on one home.
	Reset func(home string, arguments []string, out io.Writer) error
	// Uninstall performs `kast uninstall` on one home. Settle stops every workspace Host or refuses.
	Uninstall func(home string, arguments []string, out io.Writer, settle func() error) error
	// Upgrade performs `kast upgrade` on one home.
	Upgrade func(ctx context.Context, home, platform string, arguments []string, out, log io.Writer) error
	// Activate performs `kast install` that installs a build on one home.
	Activate func(ctx context.Context, home, platform string, arguments []string, out, log io.Writer) error
	// Install performs `kast install` with options on one home.
	Install func(ctx context.Context, home, platform string, arguments []string, out, log io.Writer) error
	// Agent performs `kast agent` on one installation, which is empty when none was found.
	Agent func(ctx context.Context, installation string, arguments []string, in io.Reader, out io.Writer) error
	// Baseline performs `kast baseline` and `kast workspace prepare` with one installed product.
	Baseline func(ctx context.Context, product baseline.Product, registry baseline.Registry, executable, directory string,
		environment, arguments []string, out, log io.Writer) error
	// Unset removes one variable from this process, so no child inherits it.
	Unset func(name string) error
}

// Run executes one invocation and returns the process status. The coordinator serves public queries, a reset runs here,
// and every other invocation replaces this process with the installation's JVM entry.
func Run(process Process) int {
	environment := environmentMap(process.Environment)
	homebrew := install.OwnerOf(process.Executable) == install.HomebrewOwned
	if parsed := parseInvocation(process.Arguments); homebrew && !homebrewServes(parsed) {
		return startInstalled(process, parsed, environment)
	}
	// The Homebrew command hands its whole environment to the installed Control. From here on, only a baseline command
	// receives the registry access. No later child of this process inherits it.
	registry, inherited := baseline.TakeRegistry(process.Environment)
	process.Environment, environment = inherited, environmentMap(inherited)
	if process.Unset != nil {
		if err := baseline.ForgetRegistry(process.Unset); err != nil {
			diagnose(process.Stderr, "the registry access could not leave this process: "+err.Error())
			return runtimeStatus
		}
	}
	// The Homebrew command has handed over by now, so exactly one process records a command.
	recorded := parseInvocation(process.Arguments)
	if folder, ok := recordsFolder(process, recorded, environment); ok {
		status, err := runRecorded(process, recorded, environment, folder)
		if err == nil {
			return status
		}
		diagnose(process.Stderr, "this command was not recorded: "+err.Error())
	}
	// A reset and an installation precede every read of the installation, so damage or absence there cannot block them.
	if parsed := parseInvocation(process.Arguments); parsed.entry == "management" && len(parsed.arguments) > 0 && !parsed.exportsSkill() {
		switch {
		case parsed.arguments[0] == "reset":
			return runReset(process, "reset", environment["HOME"], parsed.arguments[1:], process.Reset)
		case parsed.arguments[0] == "uninstall":
			uninstall := func(home string, arguments []string, out io.Writer) error {
				return process.Uninstall(home, arguments, out, func() error { return settleHosts(process, environment) })
			}
			status := runReset(process, "uninstall", environment["HOME"], parsed.arguments[1:], uninstall)
			if status == 0 && len(parsed.arguments) == 1 && homebrew {
				fmt.Fprintln(process.Stdout, "To remove the kast command too, run `brew uninstall kast`.")
			}
			return status
		case parsed.arguments[0] == "upgrade":
			return runUpgrade(process, "upgrade", process.Upgrade, environment["HOME"], parsed.arguments[1:])
		case homebrew && installsStable(parsed.arguments),
			installs(parsed.arguments) && install.Activates(parsed.arguments[1:]):
			return runUpgrade(process, "install", process.Activate, environment["HOME"], parsed.arguments[1:])
		case installs(parsed.arguments):
			return runInstall(process, environment["HOME"], parsed.arguments[1:])
		case parsed.arguments[0] == "recipe" || slices.Contains(recipeVerbs, parsed.arguments[0]):
			return runRecipe(process, environment, parsed.arguments)
		case parsed.arguments[0] == "agent":
			// A removal needs no installation, so its absence is the agent command's to judge.
			installation, _ := locateInstallation(process.Executable, environment)
			return runAgent(process, installation, parsed.arguments[1:])
		}
	}
	installation, err := locateInstallation(process.Executable, environment)
	if err != nil {
		diagnose(process.Stderr, "the Kast installation is unavailable. Reinstall Kast.")
		return bootstrapStatus
	}
	catalog, err := LoadCatalog(installation)
	if err != nil {
		var failure *CatalogError
		errors.As(err, &failure)
		diagnose(process.Stderr, failure.Error())
		return failure.Status()
	}
	parsed := parseInvocation(process.Arguments)
	if parsed.entry == "management" && baseline.Claims(parsed.arguments) {
		return runBaseline(catalog, installation, parsed, process, registry)
	}
	if !catalog.servedByCoordinator(parsed) {
		if process.Capture != nil && catalog.runsAsChild(parsed) && catalog.presented(process, parsed.arguments) {
			return runChild(catalog, installation, parsed, process, environment)
		}
		return execute(catalog, installation, parsed, process)
	}
	process.Arguments = parsed.arguments
	if text, ok := catalog.Help(process.Arguments); ok {
		return deliver(process.Stdout, text, catalog.status("COMPLETE"), catalog)
	}
	owner := newOwner()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	// The invocation runs beside the signal wait. A signal owns the status at once, even while the invocation is
	// blocked on stdin or stdout; cancellation then closes the connection, which cancels the coordinator's request.
	finished := make(chan int, 1)
	go func() { finished <- complete(ctx, catalog, installation, parsed, process, environment, owner) }()
	select {
	case status := <-finished:
		return status
	case signal := <-process.Signals:
		status := catalog.status("INTERRUPTED")
		if signal == syscall.SIGTERM {
			status = catalog.status("TERMINATED")
		}
		return owner.finish(status)
	}
}

// recipePath is the shipped kast-recipe command inside an installation, in the default agent composition.
const recipePath = "share/kast/agent-tools/plugins/kast/skills/kast/scripts/kast-recipe"

// recipeVerbs are the agent commands that the shipped kast-recipe command answers. Each is a first-class kast command,
// so an agent runs `kast callers --ref REF` and never needs the query layer that the recipe composes.
var recipeVerbs = []string{"find", "callers", "callees", "implementations", "uses", "walk", "affected", "impact", "check"}

// recipeCommandVariable names the kast command that the recipe runs for each query.
const recipeCommandVariable = "KAST_RECIPE_KAST"

// runRecipe replaces this process with the shipped kast-recipe command, so an agent needs no skill path:
// `kast VERB` runs one of the recipeVerbs, and `kast recipe COMMAND` runs any of its commands. The recipe runs every query
// through this same executable.
func runRecipe(process Process, environment map[string]string, arguments []string) int {
	installation, err := locateInstallation(process.Executable, environment)
	if err != nil {
		diagnose(process.Stderr, "the Kast installation is unavailable. Reinstall Kast.")
		return bootstrapStatus
	}
	recipe := filepath.Join(installation, filepath.FromSlash(recipePath))
	if !regularFile(recipe) {
		diagnose(process.Stderr, "the Kast installation has no recipe command. Reinstall Kast.")
		return bootstrapStatus
	}
	if arguments[0] == "recipe" {
		arguments = arguments[1:]
	}
	argv := append([]string{"sh", recipe}, arguments...)
	variables := slices.DeleteFunc(slices.Clone(process.Environment), func(variable string) bool {
		return strings.HasPrefix(variable, recipeCommandVariable+"=")
	})
	if process.Executable != "" {
		variables = append(variables, recipeCommandVariable+"="+process.Executable)
	}
	err = process.Exec("/bin/sh", argv, variables)
	diagnose(process.Stderr, "the recipe command could not start: "+err.Error())
	return bootstrapStatus
}

// runReset performs a reset or an uninstall beside the signal wait. A signal ends it between or inside deletions; a
// reset finishes them.
func runReset(process Process, name, home string, arguments []string,
	perform func(home string, arguments []string, out io.Writer) error) int {
	finished := make(chan error, 1)
	go func() { finished <- perform(home, arguments, process.Stdout) }()
	select {
	case err := <-finished:
		if err == nil {
			return 0
		}
		diagnose(process.Stderr, name+": "+err.Error())
		var rejection *reset.Rejection
		if errors.As(err, &rejection) && rejection.Failure == reset.UsageRejected {
			return inputStatus
		}
		return runtimeStatus
	case signal := <-process.Signals:
		diagnose(process.Stderr, name+": interrupted. Run `kast reset` again to see what remains.")
		if signal == syscall.SIGTERM {
			return terminatedStatus
		}
		return interruptedStatus
	}
}

// installs reports whether the arguments select a build or one of this process's installation modes. The JVM owns
// every other `install` vector, such as `install skill` and its help.
func installs(arguments []string) bool {
	return len(arguments) > 1 && arguments[0] == "install" && strings.HasPrefix(arguments[1], "--") &&
		slices.ContainsFunc(arguments[1:], install.Claims)
}

// installGrace bounds the wait for a cancelled installation, which restores the terminal before it returns.
const installGrace = 3 * time.Second

// runInstall performs an installation beside the signal wait. A signal cancels its transfers, which keep their bytes.
func runInstall(process Process, home string, arguments []string) int {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	finished := make(chan error, 1)
	go func() {
		finished <- process.Install(ctx, home, platform(), arguments, process.Stdout, process.Stderr)
	}()
	select {
	case err := <-finished:
		var rejection *install.Rejection
		switch {
		case err == nil:
			return 0
		case !errors.As(err, &rejection):
			diagnose(process.Stderr, "install: "+err.Error())
			return runtimeStatus
		}
		diagnose(process.Stderr, "install: "+rejection.Error()+"\n"+rejection.Next)
		if rejection.Failure == install.UsageRejected {
			return inputStatus
		}
		return runtimeStatus
	case signal := <-process.Signals:
		cancel()
		select {
		case <-finished:
		case <-time.After(installGrace):
		}
		diagnose(process.Stderr, "install: interrupted. Run the same command again to continue.")
		if signal == syscall.SIGTERM {
			return terminatedStatus
		}
		return interruptedStatus
	}
}

// settleHosts stops every workspace Host through the installed JVM entry, which owns settlement. Any other outcome is a
// refusal. The caller deletes the workspaces next, so the stop saves no index for them.
func settleHosts(process Process, environment map[string]string) error {
	installation, err := locateInstallation(process.Executable, environment)
	if err != nil {
		return &reset.Refused{Reason: "the installation is unavailable"}
	}
	catalog, err := LoadCatalog(installation)
	if err != nil {
		return &reset.Refused{Reason: err.Error()}
	}
	javaHome, err := catalog.runtimeHome(installation)
	if err != nil {
		return &reset.Refused{Reason: "the runtime is unavailable"}
	}
	command := catalog.jvmCommand(installation, javaHome, process.Executable,
		invocation{entry: "management", arguments: []string{"stop", "--all", "--json", "--for-removal"}})
	var out strings.Builder
	status, err := process.Capture(context.Background(), command, process.jvmEnvironment(), strings.NewReader(""), &out,
		io.Discard)
	if err != nil {
		return &reset.Refused{Reason: err.Error()}
	}
	if status != 0 {
		return &reset.Refused{Reason: stopFailure(out.String(), status)}
	}
	return nil
}

// stopFailure reads the failure of WorkspaceStopOutcome.Rejected or WorkspaceStopOutcome.Incomplete, and names each
// workspace whose Host did not stop.
func stopFailure(document string, status int) string {
	var rejected struct {
		Failure string `json:"failure"`
		Hosts   []struct {
			Type      string `json:"type"`
			Workspace string `json:"workspace"`
		} `json:"hosts"`
	}
	if json.Unmarshal([]byte(document), &rejected) != nil || rejected.Failure == "" {
		return fmt.Sprintf("status %d", status)
	}
	reason := strings.ToLower(strings.ReplaceAll(rejected.Failure, "_", " "))
	var workspaces []string
	for _, host := range rejected.Hosts {
		if host.Type == "REJECTED" {
			workspaces = append(workspaces, host.Workspace)
		}
	}
	if len(workspaces) > 0 {
		reason += " for " + strings.Join(workspaces, ", ")
	}
	return reason
}

// runUpgrade performs an activation beside the signal wait. A signal stops it before the installed build retires, and
// this process waits for it, because a switch that began runs to its end.
func runUpgrade(process Process, name string, perform func(ctx context.Context, home, platform string, arguments []string,
	out, log io.Writer) error, home string, arguments []string) int {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	finished := make(chan error, 1)
	go func() {
		finished <- perform(ctx, home, platform(), arguments, process.Stdout, process.Stderr)
	}()
	var interrupted os.Signal
	for {
		select {
		case err := <-finished:
			if interrupted != nil {
				diagnose(process.Stderr, name+": interrupted. Run `kast "+name+"` again.")
				if interrupted == syscall.SIGTERM {
					return terminatedStatus
				}
				return interruptedStatus
			}
			return upgradeStatus(process.Stderr, name, err)
		case signal := <-process.Signals:
			if interrupted == nil {
				interrupted = signal
				diagnose(process.Stderr, name+": stopping safely")
				cancel()
			}
		}
	}
}

func upgradeStatus(stderr io.Writer, name string, err error) int {
	var rejection *install.Rejection
	switch {
	case err == nil:
		return 0
	case !errors.As(err, &rejection):
		diagnose(stderr, name+": "+err.Error())
		return runtimeStatus
	}
	diagnose(stderr, name+": "+rejection.Error()+"\n"+rejection.Next)
	if rejection.Failure == install.UsageRejected {
		return inputStatus
	}
	return runtimeStatus
}

// runAgent performs an agent command beside the signal wait. A signal ends the running agent command; every step
// repeats safely.
func runAgent(process Process, installation string, arguments []string) int {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	finished := make(chan error, 1)
	go func() { finished <- process.Agent(ctx, installation, arguments, process.Stdin, process.Stdout) }()
	select {
	case err := <-finished:
		var rejection *agent.Rejection
		switch {
		case err == nil:
			return 0
		case !errors.As(err, &rejection):
			diagnose(process.Stderr, "agent: "+err.Error())
			return runtimeStatus
		}
		diagnose(process.Stderr, "agent: "+rejection.Error()+"\n"+rejection.Next)
		if rejection.Failure == agent.UsageRejected {
			return inputStatus
		}
		return runtimeStatus
	case signal := <-process.Signals:
		cancel()
		select {
		case <-finished:
		case <-time.After(installGrace):
		}
		diagnose(process.Stderr, "agent: interrupted. Run the same command again to continue.")
		if signal == syscall.SIGTERM {
			return terminatedStatus
		}
		return interruptedStatus
	}
}

// runChild presents one JVM command beside the signal wait. A signal ends the child, which a terminal also signals.
func runChild(catalog *Catalog, installation string, parsed invocation, process Process,
	environment map[string]string) int {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	finished := make(chan int, 1)
	go func() { finished <- captured(ctx, catalog, installation, parsed, process, environment) }()
	select {
	case status := <-finished:
		return status
	case signal := <-process.Signals:
		cancel()
		select {
		case <-finished:
		case <-time.After(childGrace):
		}
		if signal == syscall.SIGTERM {
			return catalog.status("TERMINATED")
		}
		return catalog.status("INTERRUPTED")
	}
}

func captured(ctx context.Context, catalog *Catalog, installation string, parsed invocation, process Process,
	environment map[string]string) int {
	javaHome, err := catalog.runtimeHome(installation)
	if err != nil {
		diagnose(process.Stderr, "the Kast runtime is unavailable. Reinstall Kast.")
		return catalog.status("BOOTSTRAP")
	}
	command := catalog.jvmCommand(installation, javaHome, process.Executable, parsed)
	status, err := presentChild(ctx, command, parsed, process, environment)
	if err != nil {
		diagnose(process.Stderr, "the Kast runtime could not run: "+err.Error())
		return catalog.status("BOOTSTRAP")
	}
	return status
}

// execute replaces this process with the JVM entry so lifecycle owners observe the same PID and streams.
// A bare root help flag needs only the parser's published text. Keep JVM options, explicit entries,
// debug traces and older installations on their original path.
func execute(catalog *Catalog, installation string, parsed invocation, process Process) int {
	if parsed.entry == "management" && len(process.Arguments) == 1 && !slices.Contains(process.Environment, "KAST_DEBUG=1") {
		flag := process.Arguments[0]
		if text := catalog.control.RootHelp[flag]; (flag == "--help" || flag == "-h") && text != "" {
			return deliver(process.Stdout, text, catalog.status("COMPLETE"), catalog)
		}
	}
	javaHome, err := catalog.runtimeHome(installation)
	if err != nil {
		diagnose(process.Stderr, "the Kast runtime is unavailable. Reinstall Kast.")
		return catalog.status("BOOTSTRAP")
	}
	command := catalog.jvmCommand(installation, javaHome, process.Executable, parsed)
	readProgramAhead(programFiles(installation, javaHome, parsed))
	err = process.Exec(command[0], command, process.jvmEnvironment())
	diagnose(process.Stderr, "the Kast runtime could not start: "+err.Error())
	return catalog.status("BOOTSTRAP")
}

// complete runs one invocation through delivery and records its status unless a signal already owns the result. A
// coordinator that is not reachable leaves the invocation to the JVM entry, which starts or joins one only when the
// command needs semantic evidence.
func complete(ctx context.Context, catalog *Catalog, installation string, parsed invocation, process Process,
	environment map[string]string, owner *owner) int {
	request := invocationRequest{
		Version:     wire.PublicInvocationProtocolVersion,
		Directory:   process.Directory,
		Arguments:   process.Arguments,
		Environment: environment,
	}
	presented := catalog.presented(process, process.Arguments)
	conn, err := dial(ctx, catalog.socket, catalog.socketAlias, catalog.handshake)
	if isUnreachable(err) {
		if status, settled := owner.terminal(); settled {
			return status
		}
		if process.Capture != nil && presented && catalog.runsAsChild(parsed) {
			return owner.finish(captured(ctx, catalog, installation, parsed, process, environment))
		}
		return owner.finish(execute(catalog, installation, parsed, process))
	}
	if err != nil {
		return owner.finish(failureStatus(catalog, err, process.Stderr))
	}
	done := follow(ctx, process, environment)
	completed, err := exchange(ctx, conn, request, process.Stdin)
	done()
	conn.CloseNow()
	if status, settled := owner.terminal(); settled {
		return status
	}
	if err != nil {
		return owner.finish(failureStatus(catalog, err, process.Stderr))
	}
	if environment["KAST_DEBUG"] == "1" {
		traceInvocation(process.Stderr, completed.Coordinator)
	}
	for _, line := range completed.Diagnostics {
		fmt.Fprintln(process.Stderr, line)
	}
	output := completed.Output
	// A usage rejection without --json or --jq carries no document; its guidance is in the diagnostics.
	if output == "" {
		return owner.finish(completed.ExitCode)
	}
	if presented {
		output = terminal.Document(output)
	}
	return owner.finish(deliver(process.Stdout, output, completed.ExitCode, catalog))
}

func failureStatus(catalog *Catalog, err error, stderr io.Writer) int {
	var transport *TransportError
	if !errors.As(err, &transport) {
		diagnose(stderr, "the frontend failed.")
		return catalog.status("DEFECT")
	}
	diagnose(stderr, transport.Error())
	switch transport.Failure {
	case Rejected:
		switch transport.Reason {
		case "CAPACITY_EXCEEDED", "INPUT_EXPIRED":
			return catalog.status("INPUT")
		case "LIFECYCLE_TRANSITION", "UNAVAILABLE":
			return catalog.status("RUNTIME")
		default:
			return catalog.status("PROTOCOL")
		}
	case InputUnreadable:
		return catalog.status("IO")
	case Unreachable:
		return catalog.status("BOOTSTRAP")
	default:
		return catalog.status("RUNTIME")
	}
}

// deliver writes the presented document as the public shell does: the text and one trailing newline. The write is
// unbuffered, so its completion is delivery; a failed or short write is an IO status.
func deliver(stdout io.Writer, text string, status int, catalog *Catalog) int {
	if _, err := io.WriteString(stdout, text+"\n"); err != nil {
		return catalog.status("IO")
	}
	return status
}

func environmentMap(environment []string) map[string]string {
	selected := make(map[string]string, len(environment))
	for _, entry := range environment {
		if key, value, ok := strings.Cut(entry, "="); ok && key != "" {
			selected[key] = value
		}
	}
	return selected
}

func diagnose(stderr io.Writer, message string) { fmt.Fprintln(stderr, "kast: "+message) }

// traceInvocation records which coordinator served this invocation, so warm reuse can be proven per call.
func traceInvocation(stderr io.Writer, served coordinator) {
	encoded, _ := json.Marshal(struct {
		Type              string `json:"type"`
		CallerProcessID   int    `json:"callerProcessId"`
		ServiceGeneration string `json:"serviceGeneration"`
		ProcessID         int64  `json:"processId"`
	}{"frontend_trace", os.Getpid(), served.ServiceGeneration, served.ProcessID})
	fmt.Fprintln(stderr, string(encoded))
}

// owner accepts the first terminal event, as the public shell's invocation owner does: a signal that arrives before or
// during delivery owns the status.
type owner struct {
	mutex   sync.Mutex
	settled bool
	status  int
}

func newOwner() *owner { return &owner{} }

func (o *owner) settle(status int) bool {
	o.mutex.Lock()
	defer o.mutex.Unlock()
	if o.settled {
		return false
	}
	o.settled, o.status = true, status
	return true
}

func (o *owner) terminal() (int, bool) {
	o.mutex.Lock()
	defer o.mutex.Unlock()
	return o.status, o.settled
}

// finish records status unless an earlier terminal event already owns the result, and returns the owned status.
func (o *owner) finish(status int) int {
	o.settle(status)
	owned, _ := o.terminal()
	return owned
}
