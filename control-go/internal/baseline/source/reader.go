package source

import (
	"context"
	"encoding/hex"
	"errors"
	"hash"
	"io"
	"io/fs"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

const (
	attempts   = 5
	retryDelay = 2 * time.Second
)

// errShort is a body that ended without an error before the content was complete. A connection that closes can look
// like this, so it allows a new attempt. When every attempt ends there, the content itself is short.
var errShort = errors.New("the content ended early")

// patience counts the attempts in a row that brought nothing new.
type patience struct {
	pause  func(time.Duration)
	failed int
}

// spend pauses before the next attempt, or returns the error that ends the transfer.
func (p *patience) spend(ctx context.Context, what string, err error, advanced bool) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if failure, final := errors.AsType[*Failure](err); final {
		return failure
	}
	if p.failed++; advanced {
		p.failed = 0
	} else if p.failed >= attempts {
		if errors.Is(err, errShort) {
			return reject(digestMismatch, "%s: %v", what, err)
		}
		if missing, last := errors.AsType[absent](err); last {
			return reject(notFound, "%s", string(missing))
		}
		return reject(unreachable, "%s: %.300v", what, err)
	}
	p.pause(retryDelay)
	return ctx.Err()
}

// reader streams content of a known size and digest, across as many connections as it needs.
type reader struct {
	ctx     context.Context
	origin  origin
	kind    part
	content wire.OciDescriptor
	hash    hash.Hash
	patience

	body     io.ReadCloser
	advanced bool // The current body gave a byte.
	offset   int64
	err      error
}

func (r *reader) Read(buffer []byte) (int, error) {
	if r.err != nil || len(buffer) == 0 {
		return 0, r.err
	}
	count, err := r.next(buffer)
	if err != nil {
		r.drop()
		r.err = err
	}
	return count, err
}

// Close ends the transfer. Content that was not read to io.EOF is unverified.
func (r *reader) Close() error {
	r.drop()
	r.err = fs.ErrClosed
	return nil
}

func (r *reader) drop() {
	if r.body != nil {
		r.body.Close()
		r.body = nil
	}
}

func (r *reader) next(buffer []byte) (int, error) {
	for {
		if err := r.ctx.Err(); err != nil {
			return 0, err
		}
		if r.offset == r.content.Size {
			return 0, r.verify()
		}
		count, err := r.receive(buffer[:min(int64(len(buffer)), r.content.Size-r.offset)])
		if count > 0 {
			r.hash.Write(buffer[:count])
			r.offset += int64(count)
		}
		if err != nil {
			r.drop()
			// The last bytes can arrive together with the end, or with a failure that no longer matters.
			if r.offset < r.content.Size {
				err = r.spend(r.ctx, r.content.Digest, err, r.advanced)
			} else {
				err = nil
			}
		}
		if count > 0 || err != nil {
			return count, err
		}
	}
}

func (r *reader) receive(buffer []byte) (int, error) {
	if r.body == nil {
		r.advanced = false
		body, err := r.origin.open(r.ctx, r.kind, r.content, r.offset)
		if err != nil {
			return 0, err
		}
		r.body = body
	}
	count, err := r.body.Read(buffer)
	r.advanced = r.advanced || count > 0
	if errors.Is(err, io.EOF) {
		err = errShort
	}
	return count, err
}

// verify returns io.EOF for the exact content, and rejects every other.
func (r *reader) verify() error {
	if r.body != nil {
		if count, _ := io.ReadFull(r.body, make([]byte, 1)); count > 0 {
			return reject(digestMismatch, "%s has more than %d bytes", r.content.Digest, r.content.Size)
		}
	}
	if actual := digestPrefix + hex.EncodeToString(r.hash.Sum(nil)); actual != r.content.Digest {
		return reject(digestMismatch, "%s answered bytes with the digest %s", r.content.Digest, actual)
	}
	return io.EOF
}
