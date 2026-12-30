package frontend

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

// recorder is a home with an installation of build 1.2.3 and a child that ends with status 10.
func recorder(t *testing.T, on bool, arguments ...string) (Process, string, *[]string, *bytes.Buffer) {
	t.Helper()
	home := t.TempDir()
	root := filepath.Join(home, ".local/share/kast")
	folder := filepath.Join(home, filepath.FromSlash(recordsPath))
	folders := []string{filepath.Join(root, "installation")}
	if on {
		folders = append(folders, folder)
	}
	for _, path := range folders {
		if err := os.MkdirAll(path, 0o700); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(filepath.Join(root, "management.json"), []byte(`{"product":{"version":"1.2.3"}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	executable, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	names, stderr := &[]string{}, &bytes.Buffer{}
	return Process{Executable: executable, Name: "kast", Arguments: arguments, Directory: "/work",
		Environment: []string{"HOME=" + home}, Stderr: stderr, Stdout: &bytes.Buffer{},
		Self: func(name string) (int, error) { *names = append(*names, name); return 10, nil },
	}, filepath.Join(folder, recordsFile), names, stderr
}

func TestAnExistingFolderRecordsEachCodeCommand(t *testing.T) {
	process, file, names, _ := recorder(t, true, "find", "Name", strings.Repeat("x", longestArgument+1))
	for range 2 {
		if status := Run(process); status != 10 {
			t.Fatalf("status = %d", status)
		}
	}
	if !reflect.DeepEqual(*names, []string{recordedName, recordedName}) {
		t.Fatalf("children = %q", *names)
	}
	raw, err := os.ReadFile(file)
	if err != nil {
		t.Fatal(err)
	}
	lines := strings.Split(strings.TrimSpace(string(raw)), "\n")
	if len(lines) != 2 {
		t.Fatalf("records = %q", raw)
	}
	var record wire.CommandRecord
	if err := json.Unmarshal([]byte(lines[0]), &record); err != nil {
		t.Fatal(err)
	}
	if _, err := time.Parse(time.RFC3339Nano, record.At); err != nil {
		t.Fatal(err)
	}
	want := wire.NewCommandRecord("command", wire.CommandRecordAt(record.At), record.DurationMillis, "1.2.3", "/work",
		[]string{"find", "Name", "<1025 bytes>"}, 10)
	if !reflect.DeepEqual(record, want) {
		t.Fatalf("record = %+v", record)
	}
}

func TestNothingIsRecordedOutsideTheStatedCommands(t *testing.T) {
	cases := map[string]struct {
		on        bool
		change    func(*Process)
		arguments []string
	}{
		"no folder":           {false, nil, []string{"find", "Name"}},
		"the recorded child":  {true, func(p *Process) { p.Name = recordedName }, []string{"find", "Name"}},
		"a query of a recipe": {true, func(p *Process) { p.Environment = append(p.Environment, recipeCommandVariable+"=/kast") }, []string{"query"}},
		"an upgrade":          {true, nil, []string{"upgrade"}},
		"a private entry":     {true, nil, []string{"--internal-entrypoint=query", "query"}},
		"no command":          {true, nil, nil},
	}
	for name, test := range cases {
		t.Run(name, func(t *testing.T) {
			process, file, _, _ := recorder(t, test.on, test.arguments...)
			if test.change != nil {
				test.change(&process)
			}
			if _, ok := recordsFolder(process, parseInvocation(process.Arguments), environmentMap(process.Environment)); ok {
				t.Fatal("the invocation is recorded")
			}
			if _, err := os.Stat(file); !errors.Is(err, os.ErrNotExist) {
				t.Fatal("a record exists")
			}
		})
	}
}

func TestARecordThatCannotBeWrittenKeepsTheStatus(t *testing.T) {
	process, file, _, stderr := recorder(t, true, "uses")
	if err := os.Mkdir(file, 0o700); err != nil {
		t.Fatal(err)
	}
	if status := Run(process); status != 10 || !strings.Contains(stderr.String(), "was not recorded") {
		t.Fatalf("status = %d, stderr = %q", status, stderr)
	}
}

func TestTheChildOwnsTheStatusAndReceivesSignals(t *testing.T) {
	signals := make(chan os.Signal, 1)
	if status, err := RunSelf("/bin/sh", []string{"-c", "exit 10"}, signals)(recordedName); status != 10 || err != nil {
		t.Fatalf("status = %d, %v", status, err)
	}
	signals <- syscall.SIGTERM
	if status, err := RunSelf("/bin/sleep", []string{"30"}, signals)(recordedName); status != 143 || err != nil {
		t.Fatalf("status = %d, %v", status, err)
	}
	if _, err := RunSelf("/missing", nil, signals)(recordedName); !errors.Is(err, exec.ErrNotFound) && !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("error = %v", err)
	}
}
