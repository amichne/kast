package source

import (
	"bytes"
	"context"
	"encoding/json/v2"
	"errors"
	"fmt"
	"io"
	"net/http"
	"slices"
	"strings"
	"sync"
	"testing"
	"testing/iotest"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

const (
	registryHost = "registry.example.com"
	storageHost  = "storage.example.net"
	repository   = "owner/kast-baseline"
	mediaGradle  = "application/vnd.kast.baseline.gradle.v1.tar+gzip"
	linux        = "linux-x86_64"
	macos        = "macos-aarch64"
)

var (
	here = Variant{Platform: linux, StoreRoot: "/root/store"}
	jars = bytes.Repeat([]byte("jar bytes "), 1000)
)

// fault replaces one answer: a status, headers, another body, a transport error, or a body that ends early or fails.
type fault struct {
	status    int
	header    http.Header
	body      []byte
	err       error
	cut       int
	broken    error
	noRange   bool
	wrongSpan bool
}

// call is one request as the network saw it.
type call struct{ host, path, query, span, authorization string }

// site answers scripted requests for one repository. An unexpected request fails the test.
type site struct {
	t *testing.T
	// pages has the key HOST/PATH. A page of the registry is its path after the repository.
	pages map[string][]byte
	// faults are consumed in order by the requests for one page, before the page is served.
	faults map[string][]fault
	// arrived runs before each answer.
	arrived func(call)
	lock    sync.Mutex
	calls   []call
}

func newSite(t *testing.T) *site {
	return &site{t: t, pages: map[string][]byte{}, faults: map[string][]fault{}}
}

func (s *site) RoundTrip(request *http.Request) (*http.Response, error) {
	response, err := s.serve(request)
	if err == nil {
		response.Body = io.NopCloser(live{request.Context(), response.Body})
	}
	return response, err
}

// live is a body that ends with its request, as that of a real connection does.
type live struct {
	ctx context.Context
	io.Reader
}

func (l live) Read(buffer []byte) (int, error) {
	if l.ctx.Err() != nil {
		return 0, l.ctx.Err()
	}
	return l.Reader.Read(buffer)
}

func (s *site) serve(request *http.Request) (*http.Response, error) {
	s.lock.Lock()
	defer s.lock.Unlock()
	if err := request.Context().Err(); err != nil {
		return nil, err
	}
	if request.URL.Scheme != "https" || request.Method != http.MethodGet {
		s.t.Errorf("request %s %s", request.Method, request.URL)
	}
	seen := call{request.URL.Host, strings.TrimPrefix(request.URL.Path, "/v2/"+repository+"/"), request.URL.RawQuery,
		request.Header.Get("Range"), request.Header.Get("Authorization")}
	s.calls = append(s.calls, seen)
	if s.arrived != nil {
		s.arrived(seen)
	}
	key := seen.path
	if seen.host != registryHost {
		key = seen.host + seen.path
	}
	var planned fault
	if queue := s.faults[key]; len(queue) > 0 {
		planned, s.faults[key] = queue[0], queue[1:]
	}
	page, found := s.pages[key]
	header := planned.header
	if header == nil {
		header = http.Header{}
	}
	switch {
	case planned.err != nil:
		return nil, planned.err
	case planned.status != 0 || planned.header != nil:
		return answer(planned.status, header, bytes.NewReader(planned.body)), nil
	case planned.body != nil:
		page = planned.body
	case !found:
		return answer(http.StatusNotFound, header, strings.NewReader("")), nil
	}
	status, offset := http.StatusOK, 0
	if seen.span != "" && !planned.noRange {
		if _, err := fmt.Sscanf(seen.span, "bytes=%d-", &offset); err != nil {
			s.t.Errorf("range %q", seen.span)
		}
		if offset >= len(page) {
			return answer(http.StatusRequestedRangeNotSatisfiable, header, strings.NewReader("")), nil
		}
		if planned.wrongSpan {
			offset++
		}
		status = http.StatusPartialContent
		header.Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", offset, len(page)-1, len(page)))
	}
	body := page[offset:]
	if planned.cut > 0 {
		body = body[:planned.cut]
	}
	if planned.broken != nil {
		return answer(status, header, io.MultiReader(bytes.NewReader(body), iotest.ErrReader(planned.broken))), nil
	}
	return answer(status, header, bytes.NewReader(body)), nil
}

func answer(status int, header http.Header, body io.Reader) *http.Response {
	return &http.Response{StatusCode: status, Header: header, Body: io.NopCloser(body), ContentLength: -1}
}

func (s *site) paths() []string {
	var paths []string
	for _, call := range s.calls {
		paths = append(paths, call.path)
	}
	return paths
}

func (s *site) client() *Client {
	return &Client{Transport: s, Stall: time.Minute, Pause: func(time.Duration) {}}
}

func encode(t *testing.T, value any) []byte {
	t.Helper()
	raw, err := json.Marshal(value, json.Deterministic(true))
	if err != nil {
		t.Fatal(err)
	}
	return raw
}

func describe(mediaType string, raw []byte) wire.OciDescriptor {
	return wire.NewOciDescriptor(wire.OciDescriptorMediaType(mediaType), wire.OciDescriptorDigest(digestOf(raw)), int64(len(raw)))
}

func annotated(content wire.OciDescriptor, platform, storeRoot string) wire.OciDescriptor {
	content.Annotations = &map[string]string{platformAnnotation: platform, storeRootAnnotation: storeRoot}
	return content
}

// blob publishes content by its digest.
func (s *site) blob(mediaType string, raw []byte) wire.OciDescriptor {
	s.pages["blobs/"+digestOf(raw)] = raw
	return describe(mediaType, raw)
}

// manifest publishes one manifest by its digest, after an optional change.
func (s *site) manifest(config string, change func(*wire.OciManifest)) wire.OciDescriptor {
	manifest := wire.NewOciManifest(2, mediaManifest, mediaArtifact, s.blob(mediaConfig, []byte(config)),
		[]wire.OciDescriptor{s.blob(mediaGradle, jars)})
	if change != nil {
		change(&manifest)
	}
	raw := encode(s.t, manifest)
	s.pages["manifests/"+digestOf(raw)] = raw
	return describe(mediaManifest, raw)
}

// tag publishes one document under a name and under its digest.
func (s *site) tag(name string, raw []byte) string {
	s.pages["manifests/"+name], s.pages["manifests/"+digestOf(raw)] = raw, raw
	return digestOf(raw)
}

func (s *site) index(name string, entries ...wire.OciDescriptor) string {
	return s.tag(name, encode(s.t, wire.NewOciIndex(2, mediaIndex, entries)))
}

func parse(t *testing.T, text string) Reference {
	t.Helper()
	reference, err := Parse(text)
	if err != nil {
		t.Fatal(err)
	}
	return reference
}

func latest(t *testing.T) Reference { return parse(t, registryHost+"/"+repository+":latest") }

func open(t *testing.T, client *Client, reference Reference) *Artifact {
	t.Helper()
	artifact, err := client.Open(t.Context(), reference, here)
	if err != nil {
		t.Fatal(err)
	}
	return artifact
}

func fetch(ctx context.Context, artifact *Artifact, digest string) ([]byte, error) {
	reader, err := artifact.Blob(ctx, digest)
	if err != nil {
		return nil, err
	}
	defer reader.Close()
	return io.ReadAll(reader)
}

func expect(t *testing.T, err error, want wire.BaselineObservation) *Failure {
	t.Helper()
	var failure *Failure
	if !errors.As(err, &failure) || failure.Observation != want {
		t.Fatalf("got %v, want %s", err, want)
	}
	return failure
}

// served is a client and an artifact with one layer of jars.
func served(t *testing.T) (*site, *Client, *Artifact) {
	s := newSite(t)
	s.index("latest", annotated(s.manifest("config", nil), linux, "/root/store"))
	client := s.client()
	artifact := open(t, client, latest(t))
	s.calls = nil
	return s, client, artifact
}

func TestAReferenceHasFourForms(t *testing.T) {
	hex := strings.Repeat("0a", 32)
	for text, pinned := range map[string]bool{
		"ghcr.io/amichne/kast-baseline:0.1_a":             false,
		"localhost/kast:1":                                false,
		"registry.example.com:5000/a/b/c__d:x":            false,
		"ghcr.io/amichne/kast-baseline@sha256:" + hex:     true,
		"oci:/tmp/a layout@home:here/x":                   true,
		"oci:relative":                                    true,
		"oci:/tmp/layout@sha256:" + hex:                   true,
		"oci:/tmp/with@sign":                              true,
		"xn--bcher-kva.example/" + "kast-baseline:latest": false,
	} {
		reference, err := Parse(text)
		if err != nil || reference.Pinned() != pinned || reference.String() != text {
			t.Errorf("%s: %v, pinned %t, %v", text, reference, reference.Pinned(), err)
		}
	}
	for _, text := range []string{
		"", "oci:", "ghcr.io", "ghcr.io/", "ghcr.io/kast", "ghcr.io/kast:", "ghcr.io/kast@", "owner/kast:latest",
		"ghcr.io/Kast:latest", "ghcr.io/a/../b:latest", "ghcr.io/a//b:latest", "ghcr.io/a:b/c", "ghcr.io/a?x=y:latest",
		"https://ghcr.io/kast:latest", "ghcr.io:port/kast:latest", "ghcr.io/kast@sha512:" + hex + hex,
		"ghcr.io/kast@sha256:" + strings.ToUpper(hex), "ghcr.io/kast@sha256:" + hex + "\n", "ghcr.io/kast:latest\n",
		"ghcr.io/kast:latest@sha256:" + hex, "oci:/tmp/layout@sha256:abc", "oci:/tmp/layout@sha512:" + hex, "oci:@sha256:" + hex,
		"oci:/tmp/layout\nDecision: restore", "oci:/tmp/\x1b[8mlayout",
		"person:secret@ghcr.io/kast:latest", "oci:https://person:secret@ghcr.io/kast", "ghcr.io/" + strings.Repeat("a", 256) + ":latest",
	} {
		_, err := Parse(text)
		var invalid *InvalidReference
		if !errors.As(err, &invalid) || strings.Contains(err.Error(), "secret") {
			t.Errorf("%q: %v", text, err)
		}
	}
}

func TestAtPinsTheSameRepository(t *testing.T) {
	digest := digestOf(nil)
	for from, want := range map[string]string{
		"ghcr.io/owner/kast:latest": "ghcr.io/owner/kast@" + digest, "oci:/tmp/layout": "oci:/tmp/layout@" + digest,
	} {
		if pinned := parse(t, from).At(digest); pinned.String() != want || !pinned.Pinned() || pinned != parse(t, want) {
			t.Errorf("%s became %s", from, pinned)
		}
	}
	for _, unusable := range []Reference{{}, latest(t).At("sha512:00"), latest(t).At(""), latest(t).At("sha256:../../x")} {
		_, err := newSite(t).client().Open(t.Context(), unusable, here)
		expect(t, err, manifestInvalid)
	}
}

func TestAnIndexGivesTheExactLayoutOrThePlatform(t *testing.T) {
	type entry struct{ platform, storeRoot, config string }
	exact, foreign := entry{linux, "/root/store", "exact"}, entry{macos, "/root/store", "foreign"}
	moved, other := entry{linux, "/home/x", "moved"}, entry{linux, "/home/y", "other"}
	// The digests decide between two layouts of the platform. The test states them, so that it has its own answer.
	first := map[bool]string{true: "moved", false: "other"}[newSite(t).manifest("moved", nil).Digest < newSite(t).manifest("other", nil).Digest]
	for name, test := range map[string]struct {
		entries []entry
		want    string
		refused wire.BaselineObservation
	}{
		"both facts":                   {[]entry{foreign, moved, other, exact}, "exact", ""},
		"the platform":                 {[]entry{foreign, moved, other}, first, ""},
		"the platform, listed again":   {[]entry{other, moved, foreign}, first, ""},
		"only another platform":        {[]entry{foreign, {macos, "/x", "second"}}, "", layoutAbsent},
		"the exact layout twice":       {[]entry{exact, {linux, "/root/store", "second"}}, "", manifestInvalid},
		"another layout twice":         {[]entry{exact, foreign, {macos, "/root/store", "second"}}, "", manifestInvalid},
		"one platform with two stores": {[]entry{moved, exact}, "exact", ""},
	} {
		t.Run(name, func(t *testing.T) {
			s := newSite(t)
			// Neither an entry without annotations nor one with half of them is a candidate.
			half := s.manifest("half", nil)
			half.Annotations = &map[string]string{platformAnnotation: linux}
			unknown := wire.NewOciDescriptor("application/x", "sha512:00", 1)
			entries := []wire.OciDescriptor{s.manifest("unmarked", nil), half, unknown}
			for _, entry := range test.entries {
				entries = append(entries, annotated(s.manifest(entry.config, nil), entry.platform, entry.storeRoot))
			}
			digest := s.index("latest", entries...)
			artifact, err := s.client().Open(t.Context(), latest(t), here)
			if test.refused != "" {
				expect(t, err, test.refused)
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			if string(artifact.Config()) != test.want || artifact.Digest() != digest {
				t.Errorf("config %q at %s, want %q at %s", artifact.Config(), artifact.Digest(), test.want, digest)
			}
		})
	}
}

func TestAReferenceCanNameOneManifest(t *testing.T) {
	s := newSite(t)
	manifest := s.manifest("config", nil)
	artifact := open(t, s.client(), latest(t).At(manifest.Digest))
	layers := artifact.Layers()
	if artifact.Digest() != manifest.Digest || string(artifact.Config()) != "config" || len(layers) != 1 {
		t.Fatalf("%s, %q, %v", artifact.Digest(), artifact.Config(), layers)
	}
	if raw, err := fetch(t.Context(), artifact, layers[0].Digest); err != nil || !bytes.Equal(raw, jars) {
		t.Fatalf("%d bytes, %v", len(raw), err)
	}
	_, err := artifact.Blob(t.Context(), digestOf([]byte("another")))
	expect(t, err, manifestInvalid)
}

func TestATagIsResolvedOnce(t *testing.T) {
	s := newSite(t)
	s.index("latest", annotated(s.manifest("second", nil), linux, "/root/store"))
	moved := s.pages["manifests/latest"]
	digest := s.index("latest", annotated(s.manifest("first", nil), linux, "/root/store"))
	// The tag moves before the second request.
	s.arrived = func(call) {
		if len(s.calls) == 2 {
			s.pages["manifests/latest"] = moved
		}
	}
	artifact := open(t, s.client(), latest(t))
	raw, err := fetch(t.Context(), artifact, digestOf(jars))
	if err != nil || !bytes.Equal(raw, jars) || string(artifact.Config()) != "first" || artifact.Digest() != digest {
		t.Fatalf("%q at %s, %v", artifact.Config(), artifact.Digest(), err)
	}
	if paths := s.paths(); paths[0] != "manifests/latest" || slices.Contains(paths[1:], "manifests/latest") {
		t.Errorf("requests %v", paths)
	}
	// The counterexample: a new Open follows the tag.
	if again := open(t, s.client(), latest(t)); string(again.Config()) != "second" {
		t.Errorf("the moved tag gave %q", again.Config())
	}
}

func TestEachDocumentIsAdmittedOrNamed(t *testing.T) {
	long := bytes.Repeat([]byte(" "), maximumDocument+1)
	layer := func(count int) func(*wire.OciManifest) {
		return func(manifest *wire.OciManifest) {
			manifest.Layers = nil
			for number := range count {
				manifest.Layers = append(manifest.Layers, describe(mediaGradle, fmt.Append(nil, number)))
			}
		}
	}
	changed := func(change func(*wire.OciManifest)) func(*site) {
		return func(s *site) { s.index("latest", annotated(s.manifest("config", change), linux, "/root/store")) }
	}
	document := func(raw string) func(*site) { return func(s *site) { s.tag("latest", []byte(raw)) } }
	entry := func(change func(*wire.OciDescriptor)) func(*site) {
		return func(s *site) {
			content := annotated(s.manifest("config", nil), linux, "/root/store")
			change(&content)
			s.index("latest", content)
		}
	}
	for name, test := range map[string]struct {
		publish func(*site)
		want    wire.BaselineObservation
	}{
		"16 layers":          {changed(layer(maximumLayers)), ""},
		"17 layers":          {changed(layer(maximumLayers + 1)), manifestInvalid},
		"no layer":           {changed(layer(0)), manifestInvalid},
		"no tag":             {func(*site) {}, notFound},
		"no JSON":            {document("<html>"), manifestInvalid},
		"JSON and more":      {document(`{"mediaType":"` + mediaIndex + `"} {}`), manifestInvalid},
		"a repeated name":    {document(`{"mediaType":"` + mediaIndex + `","mediaType":"` + mediaManifest + `"}`), manifestInvalid},
		"another document":   {document(`{"schemaVersion":2,"mediaType":"application/vnd.docker.distribution.manifest.v2+json"}`), manifestInvalid},
		"an oversized index": {func(s *site) { s.tag("latest", long) }, manifestInvalid},
		"no baseline":        {func(s *site) { s.index("latest", s.manifest("config", nil)) }, layoutAbsent},
		"an empty index":     {func(s *site) { s.index("latest") }, layoutAbsent},
		"a future index":     {func(s *site) { s.tag("latest", encode(s.t, wire.NewOciIndex(3, mediaIndex, nil))) }, manifestInvalid},
		"an entry by sha512": {entry(func(d *wire.OciDescriptor) { d.Digest = "sha512:00" }), manifestInvalid},
		"a negative size":    {entry(func(d *wire.OciDescriptor) { d.Size = -1 }), manifestInvalid},
		"an oversized entry": {entry(func(d *wire.OciDescriptor) { d.Size = maximumDocument + 1 }), manifestInvalid},
		"an entry too long":  {entry(func(d *wire.OciDescriptor) { d.Size++ }), digestMismatch},
		"an entry too short": {entry(func(d *wire.OciDescriptor) { d.Size-- }), digestMismatch},
		"an index in an index": {func(s *site) {
			inner := s.pages["manifests/"+s.index("inner")]
			s.index("latest", annotated(describe(mediaIndex, inner), linux, "/root/store"))
		}, manifestInvalid},
		"another artifact": {changed(func(m *wire.OciManifest) { m.ArtifactType = "application/vnd.kast.baseline.v2" }), unsupportedVersion},
		"another config":   {changed(func(m *wire.OciManifest) { m.Config.MediaType = "application/json" }), unsupportedVersion},
		// A later version can also change the layers, so its version is the answer.
		"another artifact without layers": {changed(func(m *wire.OciManifest) { m.ArtifactType, m.Layers = "x", nil }), unsupportedVersion},
		"a repeated layer":                {changed(func(m *wire.OciManifest) { m.Layers = append(m.Layers, m.Layers[0]) }), manifestInvalid},
		"a layer by sha512":               {changed(func(m *wire.OciManifest) { m.Layers[0].Digest = "sha512:00" }), manifestInvalid},
		"a layer with a path":             {changed(func(m *wire.OciManifest) { m.Layers[0].Digest = "sha256:../../../x" }), manifestInvalid},
		"a config at the limit": {func(s *site) {
			s.index("latest", annotated(s.manifest(strings.Repeat("c", maximumConfig), nil), linux, "/root/store"))
		}, ""},
		"an oversized config": {func(s *site) {
			s.index("latest", annotated(s.manifest(strings.Repeat("c", maximumConfig+1), nil), linux, "/root/store"))
		}, manifestInvalid},
		"a config with other bytes": {func(s *site) {
			changed(nil)(s)
			s.pages["blobs/"+digestOf([]byte("config"))] = []byte("gifnoc")
		}, digestMismatch},
		"a manifest with other bytes": {func(s *site) {
			content := s.manifest("config", nil)
			s.pages["manifests/"+content.Digest] = bytes.ToUpper(s.pages["manifests/"+content.Digest])
			s.index("latest", annotated(content, linux, "/root/store"))
		}, digestMismatch},
		"no config blob": {func(s *site) {
			changed(nil)(s)
			delete(s.pages, "blobs/"+digestOf([]byte("config")))
		}, notFound},
	} {
		t.Run(name, func(t *testing.T) {
			s := newSite(t)
			test.publish(s)
			_, err := s.client().Open(t.Context(), latest(t), here)
			if test.want != "" {
				expect(t, err, test.want)
			} else if err != nil {
				t.Fatal(err)
			}
		})
	}
}

func TestAPinnedDocumentWithOtherBytesIsNoAbsence(t *testing.T) {
	s := newSite(t)
	digest := s.index("latest", annotated(s.manifest("config", nil), linux, "/root/store"))
	s.pages["manifests/"+digest] = []byte(`{}`)
	_, err := s.client().Open(t.Context(), latest(t).At(digest), here)
	expect(t, err, digestMismatch)
}
