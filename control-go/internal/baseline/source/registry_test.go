package source

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"slices"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

var errReset = errors.New("connection reset")

func layerPath() string { return "blobs/" + digestOf(jars) }

func (s *site) spans() []string {
	var spans []string
	for _, call := range s.calls {
		spans = append(spans, call.span)
	}
	return spans
}

func TestADroppedBlobContinues(t *testing.T) {
	restart := http.Header{"Content-Range": {"bytes 0-9999/10000"}}
	for name, test := range map[string]struct {
		faults []fault
		spans  []string
	}{
		"at the same byte":              {[]fault{{cut: 700, broken: errReset}, {cut: 300, broken: errReset}}, []string{"", "bytes=700-", "bytes=1000-"}},
		"after an early end":            {[]fault{{cut: 700}}, []string{"", "bytes=700-"}},
		"after refused requests":        {[]fault{{err: errReset}, {status: 503}, {status: 429}, {status: 408}}, []string{"", "", "", "", ""}},
		"when the server has no ranges": {[]fault{{cut: 700, broken: errReset}, {noRange: true}}, []string{"", "bytes=700-"}},
		"when no whole answer is long enough": {[]fault{{cut: 700, broken: errReset}, {noRange: true, cut: 500, broken: errReset}},
			[]string{"", "bytes=700-", "bytes=700-"}},
		"when the server gives another range": {[]fault{{cut: 700, broken: errReset}, {wrongSpan: true}}, []string{"", "bytes=700-", ""}},
		"when the server restarts the range": {[]fault{{cut: 700, broken: errReset}, {status: 206, header: restart, body: jars}},
			[]string{"", "bytes=700-", ""}},
		"when the last byte came with a failure": {[]fault{{broken: errReset}}, []string{""}},
	} {
		t.Run(name, func(t *testing.T) {
			s, _, artifact := served(t)
			s.faults[layerPath()] = test.faults
			raw, err := fetch(t.Context(), artifact, digestOf(jars))
			if err != nil || !bytes.Equal(raw, jars) {
				t.Fatalf("%d bytes, %v", len(raw), err)
			}
			if spans := s.spans(); !slices.Equal(spans, test.spans) {
				t.Errorf("ranges %q, want %q", spans, test.spans)
			}
		})
	}
}

func TestProgressRenewsTheAttempts(t *testing.T) {
	s, _, artifact := served(t)
	for range 2 {
		s.faults[layerPath()] = append(s.faults[layerPath()], fault{cut: 10, broken: errReset})
		for range attempts - 1 {
			s.faults[layerPath()] = append(s.faults[layerPath()], fault{err: errReset})
		}
	}
	if raw, err := fetch(t.Context(), artifact, digestOf(jars)); err != nil || !bytes.Equal(raw, jars) {
		t.Fatalf("%d bytes, %v", len(raw), err)
	}
	s.calls = nil
	s.faults[layerPath()] = slices.Repeat([]fault{{err: errReset}}, attempts+1)
	_, err := fetch(t.Context(), artifact, digestOf(jars))
	if failure := expect(t, err, unreachable); !strings.Contains(failure.Detail, "connection reset") || len(s.calls) != attempts {
		t.Errorf("%v after %d requests", failure, len(s.calls))
	}
}

func TestABlobLostInTheMiddleIsUnreachable(t *testing.T) {
	for name, after := range map[string]fault{
		"no connection":       {err: errReset},
		"a server error":      {status: 503},
		"another early break": {noRange: true, cut: 100, broken: errReset},
	} {
		t.Run(name, func(t *testing.T) {
			s, _, artifact := served(t)
			s.faults[layerPath()] = append([]fault{{cut: 700, broken: errReset}}, slices.Repeat([]fault{after}, attempts)...)
			raw, err := fetch(t.Context(), artifact, digestOf(jars))
			expect(t, err, unreachable)
			if !bytes.Equal(raw, jars[:700]) || len(s.calls) != 1+attempts {
				t.Errorf("%d bytes after %d requests", len(raw), len(s.calls))
			}
		})
	}
}

func TestABlobWithOtherBytesIsAlwaysAMismatch(t *testing.T) {
	flipped := bytes.Clone(jars)
	flipped[len(flipped)-1] ^= 1
	for name, test := range map[string]struct {
		page   []byte
		faults []fault
	}{
		"other bytes":                      {flipped, nil},
		"one byte more":                    {append(bytes.Clone(jars), 'x'), nil},
		"one byte less":                    {jars[:len(jars)-1], nil},
		"nothing":                          {[]byte{}, nil},
		"less, on a server without ranges": {jars[:700], slices.Repeat([]fault{{noRange: true}}, attempts+1)},
		"another total after a drop":       {append(bytes.Clone(jars), 'x'), []fault{{cut: 700, broken: errReset}}},
		"other bytes after a drop":         {flipped, []fault{{cut: 700, broken: errReset}}},
	} {
		t.Run(name, func(t *testing.T) {
			s, _, artifact := served(t)
			s.pages[layerPath()], s.faults[layerPath()] = test.page, test.faults
			reader, err := artifact.Blob(t.Context(), digestOf(jars))
			if err != nil {
				t.Fatal(err)
			}
			raw, err := io.ReadAll(reader)
			expect(t, err, digestMismatch)
			if len(raw) > len(jars) {
				t.Errorf("%d bytes came", len(raw))
			}
			// The answer stays, so a caller that reads again gets no clean end.
			if _, again := reader.Read(make([]byte, 1)); again != err {
				t.Errorf("then %v", again)
			}
		})
	}
}

// ghcr.io answers some reads of content that it has with 404.
func TestAFalse404LosesNothing(t *testing.T) {
	s, client, _ := served(t)
	for page := range s.pages {
		s.faults[page] = slices.Repeat([]fault{{status: 404}}, attempts-1)
	}
	raw, err := fetch(t.Context(), open(t, client, latest(t)), digestOf(jars))
	if err != nil || !bytes.Equal(raw, jars) {
		t.Fatalf("%d bytes, %v", len(raw), err)
	}
}

func TestAStatusIsOneObservation(t *testing.T) {
	for status, want := range map[int]struct {
		observation wire.BaselineObservation
		requests    int
	}{
		500: {unreachable, attempts}, 503: {unreachable, attempts}, 429: {unreachable, attempts}, 408: {unreachable, attempts},
		404: {notFound, attempts}, 403: {accessDenied, 1}, 401: {accessDenied, 1}, 400: {unreachable, 1}, 206: {unreachable, 1}, 304: {unreachable, 1},
	} {
		s := newSite(t)
		s.faults["manifests/latest"] = slices.Repeat([]fault{{status: status}}, attempts+1)
		_, err := s.client().Open(t.Context(), latest(t), here)
		expect(t, err, want.observation)
		if len(s.calls) != want.requests {
			t.Errorf("%d: %d requests, want %d", status, len(s.calls), want.requests)
		}
	}
}

// challenge makes the registry want the bearer token for each page, and gives a token service at realm.
func (s *site) challenge(realm, token string) {
	header := http.Header{"Www-Authenticate": {`Basic realm="x"`,
		fmt.Sprintf(`Bearer realm="%s",service="%s",scope="repository:%s:pull,x"`, realm, registryHost, repository)}}
	s.arrived = func(seen call) {
		if seen.host == registryHost && seen.path != "/token" && seen.authorization != "Bearer "+token {
			s.faults[seen.path] = append([]fault{{status: http.StatusUnauthorized, header: header}}, s.faults[seen.path]...)
		}
	}
}

func TestARegistryTokenIsRequestedOnce(t *testing.T) {
	for _, credential := range []bool{false, true} {
		s := newSite(t)
		s.index("latest", annotated(s.manifest("config", nil), linux, "/root/store"))
		s.challenge("https://"+registryHost+"/token?account=x", "t0ken")
		s.pages["/token"] = []byte(`{"token":"t0ken","expires_in":300}`)
		client, want := s.client(), ""
		if credential {
			want = "Basic cGVyc29uOnMzY3JldA=="
			client.Credential = func(host string) (string, string, bool) { return "person", "s3cret", host == registryHost }
		}
		artifact := open(t, client, latest(t))
		if _, err := fetch(t.Context(), artifact, digestOf(jars)); err != nil {
			t.Fatal(err)
		}
		if len(s.calls) != 6 || s.calls[0].authorization != "" || s.calls[1].path != "/token" || s.calls[1].authorization != want {
			t.Fatalf("requests %+v", s.calls)
		}
		query, _ := url.ParseQuery(s.calls[1].query)
		if want := (url.Values{"account": {"x"}, "service": {registryHost}, "scope": {"repository:" + repository + ":pull,x"}}); query.Encode() != want.Encode() {
			t.Errorf("token query %v", query)
		}
	}
}

func TestAnExpiredTokenIsRenewedAtTheSameByte(t *testing.T) {
	s, _, artifact := served(t)
	s.challenge("https://"+registryHost+"/token", "second")
	s.pages["/token"] = []byte(`{"token":"second"}`)
	expired := "Bearer first"
	artifact.origin.(*registry).authorization.Store(&expired)
	s.pages[layerPath()] = jars
	s.faults[layerPath()] = []fault{{cut: 700, broken: errReset}}
	if raw, err := fetch(t.Context(), artifact, digestOf(jars)); err != nil || !bytes.Equal(raw, jars) {
		t.Fatalf("%d bytes, %v", len(raw), err)
	}
	if want := []string{layerPath(), "/token", layerPath(), layerPath()}; !slices.Equal(s.paths(), want) || s.calls[3].span != "bytes=700-" {
		t.Errorf("requests %+v", s.calls)
	}
}

// A private package without a credential otherwise looks like a registry that is broken.
func TestADeniedReadSaysWhetherACredentialWasGiven(t *testing.T) {
	const without = "This command has no credential for " + registryHost
	for name, given := range map[string]bool{"no credential": false, "a credential": true} {
		s := newSite(t)
		s.index("latest", annotated(s.manifest("config", nil), linux, "/root/store"))
		s.challenge("https://"+registryHost+"/token", "t0ken")
		s.faults["/token"] = []fault{{status: 403}}
		client := s.client()
		client.Credential = func(string) (string, string, bool) { return "person", "s3cret", given }
		_, err := client.Open(t.Context(), latest(t), here)
		if failure := expect(t, err, accessDenied); strings.Contains(failure.Error(), without) == given {
			t.Errorf("%s gives %v", name, failure)
		}
	}
}

func TestARefusedTokenIsAccessDenied(t *testing.T) {
	const secret = "s3cret"
	token := "https://" + registryHost + "/token"
	for name, test := range map[string]struct {
		realm  string
		answer fault
		page   string
		want   wire.BaselineObservation
	}{
		"refused":                {token, fault{status: 403}, "", accessDenied},
		"no token service":       {token, fault{status: 404}, "", accessDenied},
		"a service that is down": {token, fault{status: 503}, `{"token":"t0ken"}`, ""},
		"a token without effect": {token, fault{}, `{"token":"another"}`, accessDenied},
		"no token":               {token, fault{}, `{"access":"` + secret + `"}`, manifestInvalid},
		"no JSON":                {token, fault{}, secret, manifestInvalid},
		"a header in the token":  {token, fault{}, `{"token":"t0ken\r\nX: ` + secret + `"}`, manifestInvalid},
		"an oversized answer":    {token, fault{}, `{"token":"` + strings.Repeat("a", maximumToken) + `"}`, manifestInvalid},
		"another host":           {"https://auth.example.net/token", fault{}, "", accessDenied},
		"a sibling host":         {"https://auth.example.com/token", fault{}, "", accessDenied},
		"no HTTPS":               {"http://" + registryHost + "/token", fault{}, "", accessDenied},
		"no realm":               {"", fault{}, "", accessDenied},
	} {
		t.Run(name, func(t *testing.T) {
			s := newSite(t)
			s.index("latest", annotated(s.manifest("config", nil), linux, "/root/store"))
			s.challenge(test.realm, "t0ken")
			s.pages["/token"], s.faults["/token"] = []byte(test.page), []fault{test.answer}
			client := s.client()
			client.Credential = func(string) (string, string, bool) { return "person", secret, true }
			_, err := client.Open(t.Context(), latest(t), here)
			for _, seen := range s.calls {
				if seen.host != registryHost {
					t.Errorf("request %+v", seen)
				}
			}
			if test.want == "" {
				if err != nil {
					t.Fatal(err)
				}
				return
			}
			expect(t, err, test.want)
			for _, hidden := range []string{secret, "cGVyc29u", "t0ken"} {
				if strings.Contains(err.Error(), hidden) {
					t.Errorf("%v names %s", err, hidden)
				}
			}
		})
	}
}

func TestATokenServiceIsOnTheRegistryItself(t *testing.T) {
	for _, test := range []struct {
		realm, host string
		want        bool
	}{
		{"https://ghcr.io/token", "ghcr.io", true},
		{"https://gitlab.com/jwt/auth", "registry.gitlab.com", false},
		{"https://localhost:5000/token", "localhost:5000", true},
		{"https://localhost:5001/token", "localhost:5000", false},
		{"https://example.com:8443/token", "registry.example.com", false},
		{"https://auth.docker.io/token", "registry-1.docker.io", false},
		{"https://token.ghcr.io/token", "ghcr.io", false},
		{"https://hcr.io/token", "ghcr.io", false},
		{"https://io/token", "ghcr.io", false},
		{"https://0.1/token", "10.0.0.1", false},
		{"https://person@ghcr.io/token", "ghcr.io", false},
		{"http://ghcr.io/token", "ghcr.io", false},
	} {
		realm, err := url.Parse(test.realm)
		if err != nil {
			t.Fatal(err)
		}
		if got := trusted(realm, test.host); got != test.want {
			t.Errorf("%s for %s: %t", test.realm, test.host, got)
		}
	}
}

func TestARedirectGetsNoTokenAndNoTrust(t *testing.T) {
	location := func(target string) []fault { return []fault{{status: 307, header: http.Header{"Location": {target}}}} }
	signed := "?signature=s3cret"
	storagePage := "/layer"
	for name, test := range map[string]struct {
		target string
		want   wire.BaselineObservation
	}{
		"to storage":            {"https://" + storageHost + storagePage + signed, ""},
		"to a subdomain":        {"https://cdn." + registryHost + storagePage + signed, ""},
		"to another port":       {"https://" + registryHost + ":8443" + storagePage + signed, ""},
		"without HTTPS":         {"http://" + storageHost + storagePage + signed, unreachable},
		"to a broken address":   {"https://" + storageHost + "/%zz" + signed, unreachable},
		"with a user":           {"https://s3cret@" + storageHost + storagePage, unreachable},
		"to an expired address": {"https://" + storageHost + "/expired" + signed, accessDenied},
	} {
		t.Run(name, func(t *testing.T) {
			s, _, artifact := served(t)
			token := "Bearer t0ken"
			artifact.origin.(*registry).authorization.Store(&token)
			for _, host := range []string{storageHost, "cdn." + registryHost, registryHost + ":8443"} {
				s.pages[host+storagePage] = jars
			}
			// The storage names a token service. It has no right to one.
			s.faults[storageHost+"/expired"] = []fault{{status: 401,
				header: http.Header{"Www-Authenticate": {`Bearer realm="https://` + registryHost + `/token"`}}}}
			s.faults[layerPath()] = location(test.target)
			raw, err := fetch(t.Context(), artifact, digestOf(jars))
			if test.want != "" {
				expect(t, err, test.want)
				if strings.Contains(err.Error(), "s3cret") {
					t.Errorf("%v names the signature", err)
				}
			} else if err != nil || !bytes.Equal(raw, jars) {
				t.Fatalf("%d bytes, %v", len(raw), err)
			}
			for _, seen := range s.calls {
				if (seen.host == registryHost) != (seen.authorization == token) {
					t.Errorf("request %+v", seen)
				}
			}
		})
	}
}

func TestATokenRequestDoesNotCarryTheCredentialToAnotherHost(t *testing.T) {
	s := newSite(t)
	s.challenge("https://"+registryHost+"/token", "t0ken")
	s.faults["/token"] = []fault{{status: 302, header: http.Header{"Location": {"https://cdn." + registryHost + "/token"}}}}
	client := s.client()
	client.Credential = func(string) (string, string, bool) { return "person", "s3cret", true }
	_, err := client.Open(t.Context(), latest(t), here)
	expect(t, err, accessDenied)
	if last := s.calls[len(s.calls)-1]; len(s.calls) != 3 || last.host != "cdn."+registryHost || last.authorization != "" {
		t.Errorf("requests %+v", s.calls)
	}
}

func TestRedirectsEnd(t *testing.T) {
	s := newSite(t)
	s.faults["manifests/latest"] = slices.Repeat([]fault{{status: 302, header: http.Header{"Location": {"latest"}}}}, 100)
	_, err := s.client().Open(t.Context(), latest(t), here)
	expect(t, err, unreachable)
	if len(s.calls) != maximumRedirects+1 {
		t.Errorf("%d requests", len(s.calls))
	}
}

func TestACancellationStaysRecognisable(t *testing.T) {
	s, client, artifact := served(t)
	ctx, cancel := context.WithCancel(t.Context())
	reader, err := artifact.Blob(ctx, digestOf(jars))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := reader.Read(make([]byte, 10)); err != nil {
		t.Fatal(err)
	}
	cancel()
	if _, err := reader.Read(make([]byte, 10)); !errors.Is(err, context.Canceled) {
		t.Errorf("a cancelled Read gave %v", err)
	}
	for _, reference := range []Reference{latest(t), parse(t, "oci:"+t.TempDir())} {
		if _, err := client.Open(ctx, reference, here); !errors.Is(err, context.Canceled) {
			t.Errorf("a cancelled Open of %s gave %v", reference, err)
		}
	}
	// A cancellation during a pause ends the transfer before another request.
	ctx, cancel = context.WithCancel(t.Context())
	client.Pause = func(time.Duration) { cancel() }
	s.calls, s.faults["manifests/latest"] = nil, []fault{{err: errReset}}
	if _, err := client.Open(ctx, latest(t), here); !errors.Is(err, context.Canceled) || len(s.calls) != 1 {
		t.Errorf("%v after %d requests", err, len(s.calls))
	}
}

// silent never answers a Read. It ends with the request, as a real connection does.
type silent struct{ ctx context.Context }

func (s silent) Read([]byte) (int, error) { <-s.ctx.Done(); return 0, s.ctx.Err() }

type transport func(*http.Request) (*http.Response, error)

func (t transport) RoundTrip(request *http.Request) (*http.Response, error) { return t(request) }

func TestAStalledConnectionIsDropped(t *testing.T) {
	for name, stalled := range map[string]transport{
		"before the answer": func(request *http.Request) (*http.Response, error) {
			<-request.Context().Done()
			return nil, request.Context().Err()
		},
		"in the body": func(request *http.Request) (*http.Response, error) {
			return answer(200, http.Header{}, silent{request.Context()}), nil
		},
	} {
		synctest.Test(t, func(t *testing.T) {
			start := time.Now()
			_, err := (&Client{Transport: stalled, Stall: 30 * time.Second}).Open(t.Context(), latest(t), here)
			failure := expect(t, err, unreachable)
			if waited := time.Since(start); !strings.Contains(failure.Detail, "stalled") || errors.Is(err, context.Canceled) ||
				waited != attempts*30*time.Second+(attempts-1)*retryDelay {
				t.Errorf("%s: %v after %s", name, err, waited)
			}
		})
	}
}

func TestASlowConsumerIsNoStall(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		s, _, artifact := served(t)
		reader, err := artifact.Blob(t.Context(), digestOf(jars))
		if err != nil {
			t.Fatal(err)
		}
		buffer := make([]byte, 5000)
		for range 2 {
			if _, err := io.ReadFull(reader, buffer); err != nil {
				t.Fatal(err)
			}
			time.Sleep(time.Hour)
		}
		if _, err := reader.Read(buffer); err != io.EOF || len(s.calls) != 1 {
			t.Errorf("%v after %d requests", err, len(s.calls))
		}
		reader.Close()
	})
}

// The scripted transport shows each rule. This one shows them over TLS with the transport that a caller uses.
func TestARealConnectionContinuesWithoutLeakingTheToken(t *testing.T) {
	s := newSite(t)
	digest := s.index("latest", annotated(s.manifest("config", nil), linux, "/root/store"))
	var lock sync.Mutex
	var spans []string
	drop := true
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, request *http.Request) {
		path, authorization := strings.TrimPrefix(request.URL.Path, "/v2/"+repository+"/"), request.Header.Get("Authorization")
		if request.Host == "cdn.example.com" {
			lock.Lock()
			spans = append(spans, request.Header.Get("Range"))
			first := drop
			drop = false
			lock.Unlock()
			if authorization != "" {
				t.Errorf("the storage got %q", authorization)
			}
			if first {
				w.Header().Set("Content-Length", fmt.Sprint(len(jars)))
				w.Write(jars[:4096])
				w.(http.Flusher).Flush()
				panic(http.ErrAbortHandler)
			}
			http.ServeContent(w, request, "", time.Time{}, bytes.NewReader(jars))
			return
		}
		switch {
		case path == "/token":
			fmt.Fprint(w, `{"token":"t0ken"}`)
		case authorization != "Bearer t0ken":
			w.Header().Set("WWW-Authenticate", `Bearer realm="https://example.com/token",service="example.com"`)
			w.WriteHeader(http.StatusUnauthorized)
		case path == layerPath():
			http.Redirect(w, request, "https://cdn.example.com/layer", http.StatusTemporaryRedirect)
		case s.pages[path] == nil:
			http.NotFound(w, request)
		default:
			w.Write(s.pages[path])
		}
	}))
	defer server.Close()
	// The test certificate covers example.com and *.example.com. Every name leads to the one test server.
	carrier := server.Client().Transport.(*http.Transport).Clone()
	carrier.DialContext = func(ctx context.Context, network, _ string) (net.Conn, error) {
		return new(net.Dialer).DialContext(ctx, network, server.Listener.Addr().String())
	}
	defer carrier.CloseIdleConnections()
	client := &Client{Transport: carrier, Stall: time.Minute, Pause: func(time.Duration) {}}
	artifact := open(t, client, parse(t, "example.com/"+repository+":latest"))
	raw, err := fetch(t.Context(), artifact, digestOf(jars))
	if err != nil || !bytes.Equal(raw, jars) || artifact.Digest() != digest {
		t.Fatalf("%d bytes at %s, %v", len(raw), artifact.Digest(), err)
	}
	if want := []string{"", "bytes=4096-"}; !slices.Equal(spans, want) {
		t.Errorf("ranges %q, want %q", spans, want)
	}
}
