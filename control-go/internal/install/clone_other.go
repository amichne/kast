//go:build !darwin && !linux

package install

import "errors"

// cloneFile has no form here, so every runtime file is written from its archive.
func cloneFile(string, string, int64) error {
	return errors.ErrUnsupported
}
