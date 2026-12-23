package install

import (
	"os"
	"path/filepath"
	"regexp"
)

// CommandOwner is who puts `kast` on the PATH. It decides where an activation leaves the public command.
type CommandOwner int

const (
	// KastOwned means that an activation writes the public command to ~/.local/bin/kast.
	KastOwned CommandOwner = iota
	// HomebrewOwned means that Homebrew installed the running command. An activation then writes no second one: the
	// receipt names the installed Control executable, which the Homebrew command starts.
	HomebrewOwned
)

// homebrewCommand is the command inside the keg of the `kast` formula. Every Homebrew prefix ends in this layout.
var homebrewCommand = regexp.MustCompile(`/Cellar/kast/[^/]+/bin/kast$`)

// OwnerOf names the owner of one running command. Homebrew links its keg into the PATH, so the links are resolved.
func OwnerOf(executable string) CommandOwner {
	resolved, err := filepath.EvalSymlinks(executable)
	if err == nil && homebrewCommand.MatchString(filepath.ToSlash(resolved)) {
		return HomebrewOwned
	}
	return KastOwned
}

func runningOwner() CommandOwner {
	executable, err := os.Executable()
	if err != nil {
		return KastOwned
	}
	return OwnerOf(executable)
}
