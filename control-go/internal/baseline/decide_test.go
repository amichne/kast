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
		keep    = wire.BaselineDecisionKeep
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
		wire.BaselineObservationAnotherRestored:    {keep, refuse},
		wire.BaselineObservationUnknownFiles:       {keep, refuse},
		wire.BaselineObservationInUse:              {keep, refuse},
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
			// A replacement changes everything or nothing, so only a complete fit changes the machine.
			replaced := []wire.BaselineDecision{keep, refuse}[index]
			switch observation {
			case wire.BaselineObservationCompatible:
				replaced = wire.BaselineDecisionReplace
			case wire.BaselineObservationAlreadyRestored:
				replaced = reuse
			case "A_LATER_OBSERVATION":
				replaced = refuse
			}
			if got := decideReplacement(mode, observation); got != replaced {
				t.Errorf("%s of a replacement in mode %s is %s, want %s", observation, mode, got, replaced)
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
