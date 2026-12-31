package source

import (
	"context"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

const (
	maximumRedirects = 10
	maximumToken     = 64 << 10
	defaultStall     = time.Minute
)

var (
	challengeField = regexp.MustCompile(`([A-Za-z_]+)\s*=\s*(?:"([^"]*)"|([^\s",]+))`)
	// tokenForm is the bearer credential of RFC 6750, so a token cannot add a header line.
	tokenForm = regexp.MustCompile(`^[A-Za-z0-9._~+/-]+=*$`)
)

// registry reads one repository through the OCI distribution protocol.
type registry struct {
	transport  http.RoundTripper
	stall      time.Duration
	pause      func(time.Duration)
	credential func(host string) (user, secret string, ok bool)
	reference  Reference
	// authorization is the last header value that a token request gave. Concurrent readers share it.
	authorization atomic.Pointer[string]
}

func newRegistry(c *Client, r Reference, pause func(time.Duration)) *registry {
	created := &registry{transport: c.Transport, stall: c.Stall, pause: pause, credential: c.Credential, reference: r}
	if created.transport == nil {
		created.transport = http.DefaultTransport
	}
	if created.stall <= 0 {
		created.stall = defaultStall
	}
	created.authorization.Store(new(string))
	return created
}

func (r *registry) named(ctx context.Context) ([]byte, error) {
	name := r.reference.digest
	if name == "" {
		name = r.reference.tag
	}
	for retries := (patience{pause: r.pause}); ; {
		raw, err := r.document(ctx, name)
		if err == nil {
			return raw, nil
		}
		if err := retries.spend(ctx, r.reference.String(), err, false); err != nil {
			return nil, err
		}
	}
}

func (r *registry) document(ctx context.Context, name string) ([]byte, error) {
	response, err := r.request(ctx, manifests, name, 0)
	if err != nil {
		return nil, err
	}
	defer response.Body.Close()
	return io.ReadAll(io.LimitReader(response.Body, maximumDocument+1))
}

func (r *registry) open(ctx context.Context, kind part, content wire.OciDescriptor, offset int64) (io.ReadCloser, error) {
	response, err := r.request(ctx, kind, content.Digest, offset)
	if err != nil {
		return nil, err
	}
	if response.StatusCode == http.StatusPartialContent {
		// Only the start matters. The reader finds a wrong length in the bytes themselves.
		var first int64
		if _, err := fmt.Sscanf(response.Header.Get("Content-Range"), "bytes %d-", &first); err == nil && first == offset {
			return response.Body, nil
		}
		response.Body.Close()
		if response, err = r.request(ctx, kind, content.Digest, 0); err != nil {
			return nil, err
		}
	}
	// The whole content came. The reader already has the first part, and its digest covers what it gave.
	if _, err := io.CopyN(io.Discard, response.Body, offset); err != nil {
		response.Body.Close()
		if errors.Is(err, io.EOF) {
			err = errShort
		}
		return nil, err
	}
	return response.Body, nil
}

// request asks for one part of the repository. The answer is 200, or 206 when offset is not zero.
func (r *registry) request(ctx context.Context, kind part, name string, offset int64) (*http.Response, error) {
	target := &url.URL{Scheme: "https", Host: r.reference.host, Path: "/v2/" + r.reference.name + "/" + string(kind) + "/" + name}
	header := http.Header{}
	if kind == manifests {
		header.Set("Accept", mediaIndex+", "+mediaManifest)
	}
	if offset > 0 {
		header.Set("Range", "bytes="+strconv.FormatInt(offset, 10)+"-")
	}
	response, err := r.get(ctx, target, header, *r.authorization.Load())
	// A token expires during a long restore, so any request can bring a new challenge. Only the registry may ask.
	if err == nil && response.StatusCode == http.StatusUnauthorized && response.Request.URL.Host == target.Host {
		challenges := response.Header.Values("WWW-Authenticate")
		response.Body.Close()
		var authorization string
		if authorization, err = r.authorize(ctx, challenges); err != nil {
			return nil, err
		}
		r.authorization.Store(&authorization)
		response, err = r.get(ctx, target, header, authorization)
	}
	if err != nil {
		return nil, err
	}
	switch status := response.StatusCode; {
	case status == http.StatusOK || (status == http.StatusPartialContent && offset > 0):
		return response, nil
	case transient(status):
		err = fmt.Errorf("HTTP status %d", status)
	case status == http.StatusNotFound:
		err = absent(fmt.Sprintf("%s has no %s/%s", r.repository(), kind, name))
	case status == http.StatusUnauthorized || status == http.StatusForbidden:
		err = r.denied("%s: HTTP status %d for %s/%s", r.repository(), status, kind, name)
	case status == http.StatusRequestedRangeNotSatisfiable && offset > 0:
		err = reject(digestMismatch, "%s ends at or before byte %d", name, offset)
	default:
		err = reject(unreachable, "%s: HTTP status %d for %s/%s", r.repository(), status, kind, name)
	}
	response.Body.Close()
	return nil, err
}

// denied separates a wrong credential from none, because a private package then looks like a broken registry.
func (r *registry) denied(format string, values ...any) error {
	cause := fmt.Sprintf(format, values...)
	if _, _, ok := r.access(); !ok {
		cause += ". This command has no credential for " + r.reference.host
	}
	return reject(accessDenied, "%s", cause)
}

// access is the credential of this command for the registry.
func (r *registry) access() (user, secret string, ok bool) {
	if r.credential == nil {
		return "", "", false
	}
	return r.credential(r.reference.host)
}

func (r *registry) repository() string { return r.reference.host + "/" + r.reference.name }

// absent is one 404 answer. ghcr.io gives it at times for content that it has, so one such answer proves nothing.
type absent string

func (a absent) Error() string { return string(a) }

func transient(status int) bool {
	return status == http.StatusTooManyRequests || status == http.StatusRequestTimeout || status >= 500
}

// authorize gets a token from the service that the registry named.
func (r *registry) authorize(ctx context.Context, challenges []string) (string, error) {
	fields := bearer(challenges)
	realm, err := url.Parse(fields["realm"])
	if err != nil || fields["realm"] == "" {
		return "", reject(accessDenied, "%s offers no bearer token", r.reference.host)
	}
	if !trusted(realm, r.reference.host) {
		return "", reject(accessDenied, "%s names a token service on another host, or without HTTPS", r.reference.host)
	}
	query := realm.Query()
	for _, name := range []string{"service", "scope"} {
		if fields[name] != "" {
			query.Set(name, fields[name])
		}
	}
	realm.RawQuery = query.Encode()
	authorization := ""
	if user, secret, ok := r.access(); ok {
		basic := http.Request{Header: http.Header{}}
		basic.SetBasicAuth(user, secret)
		authorization = basic.Header.Get("Authorization")
	}
	response, err := r.get(ctx, realm, http.Header{}, authorization)
	if err != nil {
		return "", err
	}
	defer response.Body.Close()
	switch status := response.StatusCode; {
	case transient(status):
		return "", fmt.Errorf("HTTP status %d from the token service", status)
	case status != http.StatusOK:
		return "", r.denied("the token service of %s: HTTP status %d", r.reference.host, status)
	}
	raw, err := io.ReadAll(io.LimitReader(response.Body, maximumToken+1))
	if err != nil {
		return "", err
	}
	var document wire.RegistryToken
	// The message leaves out the parser's error, which can quote the document.
	if len(raw) > maximumToken || json.Unmarshal(raw, &document) != nil || !tokenForm.MatchString(document.Token) {
		return "", reject(manifestInvalid, "the token service of %s gave no valid token document", r.reference.host)
	}
	return "Bearer " + document.Token, nil
}

// bearer returns the fields of the first bearer challenge.
func bearer(challenges []string) map[string]string {
	fields := map[string]string{}
	for _, challenge := range challenges {
		scheme, rest, _ := strings.Cut(strings.TrimSpace(challenge), " ")
		if !strings.EqualFold(scheme, "Bearer") {
			continue
		}
		for _, match := range challengeField.FindAllStringSubmatch(rest, -1) {
			if name := strings.ToLower(match[1]); fields[name] == "" {
				fields[name] = match[2] + match[3]
			}
		}
		break
	}
	return fields
}

// trusted reports whether a token service may receive the credential of a registry host: only over HTTPS and only on
// that host, as ghcr.io does with https://ghcr.io/token. The person who set the credential named one host, so a parent
// domain is not enough: registry.gitlab.com names https://gitlab.com/jwt/auth, and that registry is not supported.
func trusted(realm *url.URL, host string) bool {
	return realm.Scheme == "https" && realm.User == nil && realm.Host == host
}

// get follows redirects itself. http.Client would keep the Authorization header for a subdomain or another port, and
// its errors quote the address of a redirect. Here the header goes only to the exact host of the first request, and
// each hop must use HTTPS. The body fails when a Read waits longer than the stall limit.
func (r *registry) get(ctx context.Context, target *url.URL, header http.Header, authorization string) (*http.Response, error) {
	ctx, cancel := context.WithCancelCause(ctx)
	stalled := time.AfterFunc(r.stall, func() { cancel(errors.New("the connection stalled")) })
	release := func() { stalled.Stop(); cancel(nil) }
	response, err := r.follow(ctx, target, header, authorization)
	if err != nil {
		if cause := context.Cause(ctx); cause != nil {
			err = cause
		}
		release()
		return nil, err
	}
	stalled.Stop()
	response.Body = &watched{body: response.Body, ctx: ctx, stalled: stalled, stall: r.stall, release: release}
	return response, nil
}

func (r *registry) follow(ctx context.Context, target *url.URL, header http.Header, authorization string) (*http.Response, error) {
	first := target.Host
	for range maximumRedirects + 1 {
		if target.Scheme != "https" || target.User != nil {
			return nil, reject(unreachable, "%s: unsafe redirect", r.reference.host)
		}
		request, err := http.NewRequestWithContext(ctx, http.MethodGet, target.String(), nil)
		if err != nil {
			return nil, reject(unreachable, "%s: a redirect names no valid address", r.reference.host)
		}
		request.Header = header.Clone()
		request.Header.Set("User-Agent", "kast-baseline")
		// Without this, Go asks for gzip and unpacks it, and the bytes no longer have their digest.
		request.Header.Set("Accept-Encoding", "identity")
		if authorization != "" && target.Host == first {
			request.Header.Set("Authorization", authorization)
		}
		response, err := r.transport.RoundTrip(request)
		if err != nil {
			return nil, err
		}
		switch response.StatusCode {
		case http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther,
			http.StatusTemporaryRedirect, http.StatusPermanentRedirect:
		default:
			response.Request = request
			return response, nil
		}
		response.Body.Close()
		if target, err = target.Parse(response.Header.Get("Location")); err != nil {
			return nil, reject(unreachable, "%s: a redirect names no valid address", r.reference.host)
		}
	}
	return nil, reject(unreachable, "%s: more than %d redirects", r.reference.host, maximumRedirects)
}

// watched limits the time of each Read, not the time between two. A consumer that writes to a slow disk is no stall.
type watched struct {
	body    io.ReadCloser
	ctx     context.Context
	stalled *time.Timer
	stall   time.Duration
	release func()
}

func (w *watched) Read(buffer []byte) (int, error) {
	w.stalled.Reset(w.stall)
	defer w.stalled.Stop()
	count, err := w.body.Read(buffer)
	if cause := context.Cause(w.ctx); cause != nil && err != nil && !errors.Is(err, io.EOF) {
		err = cause
	}
	return count, err
}

func (w *watched) Close() error {
	defer w.release()
	return w.body.Close()
}
