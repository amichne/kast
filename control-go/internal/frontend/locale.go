package frontend

import (
	"runtime"
	"slices"
	"strings"
)

// A Java process on Linux converts arguments and file names with the character
// set of its locale, also when file.encoding is UTF-8. Without a locale it can
// read neither an argument nor a project file outside ASCII. Coordinator
// requests keep the original environment.
func (p Process) jvmEnvironment() []string {
	if runtime.GOOS != "linux" {
		return p.Environment
	}
	vars := environmentMap(p.Environment)
	key, locale := "LC_CTYPE", vars["LC_CTYPE"]
	if all := vars["LC_ALL"]; all != "" {
		key, locale = "LC_ALL", all
	} else if locale == "" {
		locale = vars["LANG"]
	}
	switch locale {
	case "", "C", "POSIX":
		prefix := key + "="
		env := slices.Clone(p.Environment)
		for i, entry := range env {
			if strings.HasPrefix(entry, prefix) {
				env[i] = prefix + "C.UTF-8"
				return env
			}
		}
		return append(env, prefix+"C.UTF-8")
	default:
		return p.Environment
	}
}
