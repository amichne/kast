package baseline

import (
	"testing"

	"github.com/amichne/kast/frontend/internal/wire"
)

// The table is the published contract, by observation: what `auto` does, then what `required` does.
func TestEachObservationHasOneDecisionInEachMode(t *testing.T) {
	const (
		restore = wire.BaselineDecisionRestore
		reuse   = wire.BaselineDecisionReuse
		cold    = wire.BaselineDecisionCold
		refuse  = wire.BaselineDecisionRefuse
	)
	table := map[wire.BaselineObservation][2]wire.BaselineDecision{
		wire.BaselineObservationCompatible:         {restore, restore},
		wire.BaselineObservationPartlyCompatible:   {restore, refuse},
		wire.BaselineObservationAlreadyRestored:    {reuse, reuse},
		wire.BaselineObservationIncompatible:       {cold, refuse},
		wire.BaselineObservationNotConfigured:      {cold, refuse},
		wire.BaselineObservationUnreachable:        {cold, refuse},
		wire.BaselineObservationNotFound:           {cold, refuse},
		wire.BaselineObservationAccessDenied:       {cold, refuse},
		wire.BaselineObservationLayoutAbsent:       {cold, refuse},
		wire.BaselineObservationUnsupportedVersion: {cold, refuse},
		wire.BaselineObservationUnpinned:           {refuse, refuse},
		wire.BaselineObservationDigestMismatch:     {refuse, refuse},
		wire.BaselineObservationManifestInvalid:    {refuse, refuse},
		wire.BaselineObservationIndexRejected:      {refuse, refuse},
		wire.BaselineObservationStorageUnavailable: {refuse, refuse},
		"A_LATER_OBSERVATION":                      {refuse, refuse},
	}
	for observation, want := range table {
		for index, mode := range []wire.BaselineMode{wire.BaselineModeAuto, wire.BaselineModeRequired} {
			if got := decide(mode, observation); got != want[index] {
				t.Errorf("%s in mode %s is %s, want %s", observation, mode, got, want[index])
			}
		}
		if table[observation][1] == refuse && advice[observation] == "" && observation != "A_LATER_OBSERVATION" {
			t.Errorf("a refusal for %s names no next action", observation)
		}
	}
	if got := decide(wire.BaselineModeOff, wire.BaselineObservationDisabled); got != cold {
		t.Errorf("off is %s, want %s", got, cold)
	}
}
