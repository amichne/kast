package archive

import (
	"context"
	"fmt"
)

// Failure is the closed set of reasons a component is not packed or not extracted.
type Failure string

const (
	SelectionInvalid    Failure = "SELECTION_INVALID"
	ComponentAbsent     Failure = "COMPONENT_ABSENT"
	SourceUnreadable    Failure = "SOURCE_UNREADABLE"
	StorageUnwritable   Failure = "STORAGE_UNWRITABLE"
	TargetOccupied      Failure = "TARGET_OCCUPIED"
	OutsideSelection    Failure = "OUTSIDE_SELECTION"
	UnsafePath          Failure = "UNSAFE_PATH"
	ForbiddenType       Failure = "FORBIDDEN_TYPE"
	ForbiddenMode       Failure = "FORBIDDEN_MODE"
	DuplicateEntry      Failure = "DUPLICATE_ENTRY"
	BeneathNonDirectory Failure = "BENEATH_NON_DIRECTORY"
	EscapingLink        Failure = "ESCAPING_LINK"
	TooManyBytes        Failure = "TOO_MANY_BYTES"
	TooManyEntries      Failure = "TOO_MANY_ENTRIES"
	MalformedArchive    Failure = "MALFORMED_ARCHIVE"
	Interrupted         Failure = "INTERRUPTED"
)

// Rejection is one failure, the archive path that it concerns, if any, and what was wrong.
type Rejection struct {
	Failure Failure
	Path    string
	Detail  string
}

func (r *Rejection) Error() string {
	if r.Path == "" {
		return string(r.Failure) + ": " + r.Detail
	}
	return fmt.Sprintf("%s: %q: %s", r.Failure, r.Path, r.Detail)
}

// maximumReported bounds the path in a rejection. A crafted archive can name a path of a megabyte.
const maximumReported = 512

func reject(failure Failure, path, format string, values ...any) error {
	if len(path) > maximumReported {
		path = path[:maximumReported] + "..."
	}
	return &Rejection{Failure: failure, Path: path, Detail: fmt.Sprintf(format, values...)}
}

func interrupted(ctx context.Context) error {
	if ctx.Err() == nil {
		return nil
	}
	return reject(Interrupted, "", "%v", context.Cause(ctx))
}
