package frontend

import (
	"io/fs"
	"os"
	"path/filepath"
)

// readAheadWindow is the default read-ahead size of Linux. The kernel cuts a longer request to its own window.
const readAheadWindow = 128 << 10

// programFiles names the directories that the JVM entry reads first, the most urgent one first. The coordinator starts
// the Host, so its entry also names the libraries of the IDE, which lie beside the Java home of the Linux runtime.
func programFiles(installation, javaHome string, parsed invocation) []string {
	directories := []string{filepath.Join(installation, "lib"), javaHome}
	if parsed.entry == "service" {
		directories = append(directories, filepath.Join(filepath.Dir(javaHome), "lib"))
	}
	return directories
}

// readAhead asks for each regular file below the directories, one window at a time. A JVM reads these files in small
// parts, one after the other. On a disk of a new cloud session each part waits some milliseconds, but the disk answers
// many requests at the same time. The request is only advice: a file that cannot be read stays for the JVM to report.
func readAhead(directories []string, advise func(file *os.File, offset, length int64) error) {
	for _, directory := range directories {
		_ = filepath.WalkDir(directory, func(path string, entry fs.DirEntry, err error) error {
			if err != nil || !entry.Type().IsRegular() {
				return nil
			}
			file, err := os.Open(path)
			if err != nil {
				return nil
			}
			defer file.Close()
			info, err := file.Stat()
			if err != nil {
				return nil
			}
			for offset := int64(0); offset < info.Size(); offset += readAheadWindow {
				if advise(file, offset, min(readAheadWindow, info.Size()-offset)) != nil {
					return nil
				}
			}
			return nil
		})
	}
}
