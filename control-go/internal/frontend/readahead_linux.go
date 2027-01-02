//go:build linux

package frontend

import (
	"os"

	"golang.org/x/sys/unix"
)

// readProgramAhead returns before the disk answers, and the kernel continues after this process became the JVM. For
// files in memory it costs about 10 ms.
func readProgramAhead(directories []string) {
	readAhead(directories, func(file *os.File, offset, length int64) error {
		return unix.Fadvise(int(file.Fd()), offset, length, unix.FADV_WILLNEED)
	})
}
