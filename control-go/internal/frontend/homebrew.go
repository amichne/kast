package frontend

import (
	"io"
	"path/filepath"
	"slices"
)

// The command of the Homebrew formula owns the lifecycle of the product: `brew upgrade` replaces it, and it installs,
// upgrades and removes the build beneath the user's home. The installed build answers every other command, so the two
// never answer one command with different code.

var lifecycleVerbs = []string{"upgrade", "uninstall", "reset"}

// homebrewServes reports whether the Homebrew command runs an invocation itself.
func homebrewServes(parsed invocation) bool {
	return parsed.entry == "management" && len(parsed.arguments) > 0 && !parsed.exportsSkill() &&
		(slices.Contains(lifecycleVerbs, parsed.arguments[0]) || installsStable(parsed.arguments) ||
			installs(parsed.arguments))
}

// installsStable recognizes `kast install` alone, the documented first command after `brew install`.
func installsStable(arguments []string) bool { return len(arguments) == 1 && arguments[0] == "install" }

const homebrewHelp = `Kast answers questions about the Kotlin and Java code of a Gradle project.

This command is ready, but no Kast build is installed yet:
  kast install             Download and install the latest stable build
  kast install --dry-run   Show that build and its size without downloading it

The build goes to ~/.local/share/kast. After that, kast --help lists every command.
`

// startInstalled replaces this process with the installed Control executable. The command property keeps the name that
// the person ran, which `kast status` reports.
func startInstalled(process Process, parsed invocation, environment map[string]string) int {
	installation, err := locateInstallation(process.Executable, environment)
	if err != nil {
		if asksRootHelp(parsed) {
			if _, err := io.WriteString(process.Stdout, homebrewHelp); err != nil {
				return runtimeStatus
			}
			return 0
		}
		diagnose(process.Stderr, "no Kast build is installed yet. Run `kast install`.")
		return bootstrapStatus
	}
	command := filepath.Join(installation, filepath.FromSlash(payloadPath))
	argv := []string{command}
	// Root help has a published text for the exact vector only.
	if !asksRootHelp(parsed) {
		argv = append(argv, "-D"+commandProperty+"="+process.Executable)
	}
	err = process.Exec(command, append(argv, process.Arguments...), process.Environment)
	diagnose(process.Stderr, "the installed build could not start: "+err.Error()+
		"\nRun `kast reset` to see what it would remove, then run `kast install`.")
	return bootstrapStatus
}

func asksRootHelp(parsed invocation) bool {
	return parsed.entry == "management" && (len(parsed.arguments) == 0 ||
		(len(parsed.arguments) == 1 && slices.Contains([]string{"--help", "-h"}, parsed.arguments[0])))
}
