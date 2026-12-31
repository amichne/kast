package source

import (
	"fmt"

	"github.com/amichne/kast/frontend/internal/wire"
)

// The observations that this package makes. DigestMismatch and ManifestInvalid prove that something answers under the
// name, so they are never reported as an absence: an absence lets the `auto` mode start cold.
const (
	unreachable        = wire.BaselineObservationUnreachable
	notFound           = wire.BaselineObservationNotFound
	accessDenied       = wire.BaselineObservationAccessDenied
	layoutAbsent       = wire.BaselineObservationLayoutAbsent
	unsupportedVersion = wire.BaselineObservationUnsupportedVersion
	digestMismatch     = wire.BaselineObservationDigestMismatch
	manifestInvalid    = wire.BaselineObservationManifestInvalid
)

// Failure is what was observed instead of a usable baseline. Detail never holds a credential, a token, or the address
// that a redirect named, because such an address can carry a signature.
type Failure struct {
	Observation wire.BaselineObservation
	Detail      string
}

func (f *Failure) Error() string { return string(f.Observation) + ": " + f.Detail }

func reject(observation wire.BaselineObservation, format string, values ...any) error {
	return &Failure{Observation: observation, Detail: fmt.Sprintf(format, values...)}
}
