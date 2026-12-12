//go:build !darwin

package install

import "errors"

// cloneFile has no form here, so every runtime file is written from its archive.
func cloneFile(string, string) error {
	return errors.ErrUnsupported
}
