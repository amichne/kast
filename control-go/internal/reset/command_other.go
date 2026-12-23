//go:build !darwin

package reset

// InstallCommand is the documented installation command of this platform.
const InstallCommand = `/bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/amichne/kast/main/install.sh)"`
