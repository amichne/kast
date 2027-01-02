package baseline

import (
	"context"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

// The names beneath the state directory. The management CLI reads the journal and the receipt, so the wire package
// owns their documents and BaselineJournal.PATH and BaselineReceipt.PATH name the same files.
const (
	stateDirectory = "shared/baselines"
	journalName    = "journal.json"
	receiptName    = "receipt.json"
	lockName       = "restore.lock"
	stagingPrefix  = "staging-"
	// A sweep never deletes these two. The first belongs to a journal, and the second holds files of a person.
	retiredPrefix = "retired-"
	keptPrefix    = "kept-"
)

// maximumRecord bounds a journal or a receipt.
const maximumRecord = 1 << 20

// store is the state directory of one workspace store. Every change needs its lock.
type store struct{ directory string }

func openStore(root string) store {
	return store{filepath.Join(root, filepath.FromSlash(stateDirectory))}
}

// lock waits for another restore, because its result can be what this one wants. After a wait, facts about the machine
// that the caller learned before can be old.
func (s store) lock(ctx context.Context, log io.Writer) (release func(), waited bool, err error) {
	if err := os.MkdirAll(s.directory, 0o700); err != nil {
		return nil, waited, unwritable(err)
	}
	file, err := os.OpenFile(filepath.Join(s.directory, lockName), os.O_CREATE|os.O_RDWR|syscall.O_NOFOLLOW, 0o600)
	if err != nil {
		return nil, waited, unwritable(err)
	}
	for ; ; waited = true {
		err := syscall.Flock(int(file.Fd()), syscall.LOCK_EX|syscall.LOCK_NB)
		if err == nil {
			return func() { file.Close() }, waited, nil
		}
		if !errors.Is(err, syscall.EWOULDBLOCK) && !errors.Is(err, syscall.EINTR) {
			file.Close()
			return nil, waited, unwritable(err)
		}
		if !waited {
			fmt.Fprintln(log, "kast: another baseline restore is running; waiting for it")
		}
		select {
		case <-ctx.Done():
			file.Close()
			return nil, waited, ctx.Err()
		case <-time.After(200 * time.Millisecond):
		}
	}
}

// read decodes a record that this package wrote. Absence is not an error.
func read[T any](s store, name string) (record T, found bool, err error) {
	file, err := os.Open(filepath.Join(s.directory, name))
	if errors.Is(err, fs.ErrNotExist) {
		return record, false, nil
	}
	if err != nil {
		return record, false, unwritable(err)
	}
	defer file.Close()
	if err := json.UnmarshalRead(io.LimitReader(file, maximumRecord), &record); err != nil {
		return record, false, reject(StoreUnwritable, "Move that file away, then run the same command again.",
			"%s is damaged: %v", file.Name(), err)
	}
	return record, true, nil
}

func (s store) journal() (wire.BaselineJournal, bool, error) {
	return read[wire.BaselineJournal](s, journalName)
}

func (s store) receipt() (wire.BaselineReceipt, bool, error) {
	return read[wire.BaselineReceipt](s, receiptName)
}

// supplied are all components that a receipt records.
func supplied(receipt wire.BaselineReceipt) []wire.BaselineRestored {
	restored := slices.Clone(receipt.Restored)
	if receipt.Earlier != nil {
		restored = append(restored, *receipt.Earlier...)
	}
	return restored
}

// held is the receipt while this machine still has something that it records. Otherwise no state is restored here.
func (s store) held(workspace wire.BaselineWorkspace) (*wire.BaselineReceipt, error) {
	receipt, found, err := s.receipt()
	if err != nil || !found {
		return nil, err
	}
	if receipt.Donor != "" && (workspace.Prepared || workspace.Seedable) {
		return &receipt, nil
	}
	for _, restored := range supplied(receipt) {
		if restored.Target == "" {
			continue
		}
		if present, err := exists(restored.Target); err != nil {
			return nil, unwritable(err)
		} else if present {
			return &receipt, nil
		}
	}
	return nil, nil
}

// write replaces a record durably: a reader sees the previous one or the complete new one, also after a power loss.
func (s store) write(name string, record any) error {
	file, err := os.CreateTemp(s.directory, "."+name+"-")
	if err != nil {
		return unwritable(err)
	}
	defer os.Remove(file.Name())
	err = json.MarshalWrite(file, record)
	err = errors.Join(err, file.Sync(), file.Close())
	if err == nil {
		err = os.Rename(file.Name(), filepath.Join(s.directory, name))
	}
	if err == nil {
		err = syncDirectory(s.directory)
	}
	if err != nil {
		return unwritable(err)
	}
	return nil
}

// remove deletes a record durably.
func (s store) remove(name string) error {
	err := os.Remove(filepath.Join(s.directory, name))
	if err == nil || errors.Is(err, fs.ErrNotExist) {
		err = syncDirectory(s.directory)
	}
	if err != nil {
		return unwritable(err)
	}
	return nil
}

// sweep deletes what an interrupted transfer left. The caller holds the lock and has finished any journal.
func (s store) sweep() error {
	entries, err := os.ReadDir(s.directory)
	if err != nil {
		return unwritable(err)
	}
	for _, entry := range entries {
		if strings.HasPrefix(entry.Name(), stagingPrefix) {
			if err := discard(filepath.Join(s.directory, entry.Name())); err != nil {
				return unwritable(err)
			}
		}
	}
	return nil
}

// discard deletes a tree of this package. A tree that Gradle unpacked can hold directories without write permission.
func discard(path string) error {
	err := os.RemoveAll(path)
	if !errors.Is(err, fs.ErrPermission) {
		return err
	}
	err = filepath.WalkDir(path, func(name string, entry fs.DirEntry, err error) error {
		if err != nil || !entry.IsDir() {
			return err
		}
		return os.Chmod(name, 0o700)
	})
	return errors.Join(err, os.RemoveAll(path))
}

func syncDirectory(path string) error {
	directory, err := os.Open(path)
	if err != nil {
		return err
	}
	return errors.Join(directory.Sync(), directory.Close())
}

func exists(path string) (bool, error) {
	_, err := os.Lstat(path)
	if errors.Is(err, fs.ErrNotExist) {
		return false, nil
	}
	return err == nil, err
}
