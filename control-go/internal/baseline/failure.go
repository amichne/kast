package baseline

import (
	"errors"
	"fmt"

	"github.com/amichne/kast/frontend/internal/baseline/archive"
	"github.com/amichne/kast/frontend/internal/baseline/source"
	"github.com/amichne/kast/frontend/internal/wire"
)

// Failure is the closed set of reasons an invocation does not finish.
type Failure string

const (
	UsageRejected Failure = "USAGE_REJECTED"
	// BaselineRefused is a decision about the baseline. The detail begins with its observation.
	BaselineRefused Failure = "BASELINE_REFUSED"
	IndexNotUsed    Failure = "INDEX_NOT_USED"
	ModelNotUsed    Failure = "MODEL_NOT_USED"
	StoreBusy       Failure = "STORE_BUSY"
	StoreUnwritable Failure = "STORE_UNWRITABLE"
	ProductRefused  Failure = "PRODUCT_REFUSED"
	BuildFailed     Failure = "BUILD_FAILED"
	SourceUnfit     Failure = "SOURCE_UNFIT"
	OutputUnfit     Failure = "OUTPUT_UNFIT"
	EvidenceMissing Failure = "EVIDENCE_MISSING"
)

// Rejection is one failure, what it concerns, and the next action.
type Rejection struct {
	Failure Failure
	Detail  string
	Next    string
}

func (r *Rejection) Error() string { return string(r.Failure) + ": " + r.Detail }

func reject(failure Failure, next, format string, values ...any) error {
	return &Rejection{Failure: failure, Detail: fmt.Sprintf(format, values...), Next: next}
}

const retryAdvice = "Run the same command again. It continues from the completed steps."

func unwritable(err error) error {
	return reject(StoreUnwritable, "Correct the cause. "+retryAdvice, "%v", err)
}

// spoiled is an observation that a transfer made after the plan.
type spoiled struct {
	observation wire.BaselineObservation
	detail      string
}

func (s *spoiled) Error() string { return string(s.observation) + ": " + s.detail }

// observed reads an error of a transfer as an observation. Any other error, such as a signal, is none.
func observed(err error) (*spoiled, bool) {
	var own *spoiled
	if errors.As(err, &own) {
		return own, true
	}
	var absent *source.Failure
	if errors.As(err, &absent) {
		return &spoiled{absent.Observation, absent.Detail}, true
	}
	var unfit *archive.Rejection
	if !errors.As(err, &unfit) || unfit.Failure == archive.Interrupted {
		return nil, false
	}
	if unfit.Failure == archive.StorageUnwritable || unfit.Failure == archive.TargetOccupied {
		return &spoiled{wire.BaselineObservationStorageUnavailable, unfit.Error()}, true
	}
	return &spoiled{wire.BaselineObservationManifestInvalid, unfit.Error()}, true
}
