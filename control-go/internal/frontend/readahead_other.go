//go:build !linux

package frontend

// readProgramAhead does nothing here: only a cloud session on Linux showed a start that waits for its disk.
func readProgramAhead([]string) {}
