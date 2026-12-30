package frontend

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"syscall"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

// recordsPath is the folder beneath HOME that turns recording on by its existence. Kast never creates it.
const recordsPath = ".local/state/kast/records"

// recordsFile holds one JSON document for each line.
const recordsFile = "records.jsonl"

// recordedName is the process name of the child that runs a recorded command. That child records nothing itself.
const recordedName = "kast-recorded"

// recordedCommands are the commands that answer a question about code or change it. A command that replaces or removes
// the installation keeps the process that its lifecycle owners observe, so it is never recorded.
var recordedCommands = append([]string{"recipe", "query", "result", "source", "diagnostic", "declared-effects",
	"inspection", "rule", "edit"}, recipeVerbs...)

// longestArgument bounds what a record keeps of one argument.
const longestArgument = 1024

// recordsFolder returns the folder that receives this invocation's record, or false when nothing records it.
func recordsFolder(process Process, parsed invocation, environment map[string]string) (string, bool) {
	home, nested := environment["HOME"], environment[recipeCommandVariable] != ""
	if process.Self == nil || process.Name == recordedName || nested || !filepath.IsAbs(home) ||
		parsed.entry != "management" || len(parsed.arguments) == 0 ||
		!slices.Contains(recordedCommands, parsed.arguments[0]) {
		return "", false
	}
	folder := filepath.Join(home, filepath.FromSlash(recordsPath))
	info, err := os.Lstat(folder)
	return folder, err == nil && info.IsDir()
}

// runRecorded runs the same command as a child and appends its record. The command's streams and status are its own;
// a record that cannot be written costs one line on stderr.
func runRecorded(process Process, parsed invocation, environment map[string]string, folder string) (int, error) {
	build := installedBuild(process.Executable, environment)
	start := time.Now()
	status, err := process.Self(recordedName)
	if err != nil {
		return 0, err
	}
	record := wire.NewCommandRecord("command", wire.CommandRecordAt(start.UTC().Format(time.RFC3339Nano)),
		time.Since(start).Milliseconds(), wire.CommandRecordBuild(build), wire.CommandRecordDirectory(process.Directory),
		boundedArguments(parsed.arguments), status)
	if err := appendRecord(folder, record); err != nil {
		diagnose(process.Stderr, "this command was not recorded: "+err.Error())
	}
	return status, nil
}

func boundedArguments(arguments []string) []string {
	bounded := slices.Clone(arguments)
	for i, argument := range bounded {
		if len(argument) > longestArgument {
			bounded[i] = fmt.Sprintf("<%d bytes>", len(argument))
		}
	}
	return bounded
}

// installedBuild names the build that the management receipt records, or UNKNOWN when it cannot be read.
func installedBuild(executable string, environment map[string]string) string {
	const unknown = "UNKNOWN"
	installation, err := locateInstallation(executable, environment)
	if err != nil {
		return unknown
	}
	product, err := readProduct(installation)
	if err != nil || product.version == "" {
		return unknown
	}
	return product.version
}

// appendRecord writes one line in one call, so records of concurrent commands do not mix.
func appendRecord(folder string, record wire.CommandRecord) error {
	line, err := json.Marshal(record)
	if err != nil {
		return err
	}
	file, err := os.OpenFile(filepath.Join(folder, recordsFile), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	_, err = file.Write(append(line, '\n'))
	return errors.Join(err, file.Close())
}

// RunSelf is the native Self: this executable with the same arguments, streams and process group, under another
// process name. It passes a signal on, and the child then owns the status.
func RunSelf(executable string, arguments []string, signals <-chan os.Signal) func(name string) (int, error) {
	return func(name string) (int, error) {
		command := exec.Command(executable, arguments...)
		command.Args[0] = name
		command.Stdin, command.Stdout, command.Stderr = os.Stdin, os.Stdout, os.Stderr
		if err := command.Start(); err != nil {
			return 0, err
		}
		finished := make(chan error, 1)
		go func() { finished <- command.Wait() }()
		for {
			select {
			case signal := <-signals:
				// The child can end first; its status then arrives on the other channel.
				_ = command.Process.Signal(signal)
			case err := <-finished:
				return childStatus(err)
			}
		}
	}
}

// childStatus is the status a shell reports for a finished child.
func childStatus(err error) (int, error) {
	var exited *exec.ExitError
	switch {
	case err == nil:
		return 0, nil
	case errors.As(err, &exited) && exited.Exited():
		return exited.ExitCode(), nil
	case errors.As(err, &exited):
		return 128 + int(exited.Sys().(syscall.WaitStatus).Signal()), nil
	default:
		return 0, err
	}
}
