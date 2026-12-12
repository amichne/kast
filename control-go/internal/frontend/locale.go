package frontend

import (
	"runtime"
	"slices"
	"strings"
	"unicode/utf8"
)

// Linux Java launchers decode argv using the native character set, even when
// file.encoding is UTF-8. Limit the locale adjustment to JVM calls that need
// it. Native commands and coordinator requests keep the original environment.
func (p Process) jvmEnvironment(command []string) []string {
	if runtime.GOOS != "linux" || (!nonASCII(p.Directory) && !slices.ContainsFunc(command, nonASCII)) {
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

func nonASCII(s string) bool {
	for i := 0; i < len(s); i++ {
		if s[i] >= utf8.RuneSelf {
			return true
		}
	}
	return false
}
