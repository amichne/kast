// Package source finds a workspace baseline by its reference and streams its verified blobs, from an OCI registry over
// HTTPS or from a local OCI layout. It also writes a local layout. It never writes to a registry.
package source

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json/v2"
	"io"
	"net/http"
	"slices"
	"time"

	"github.com/amichne/kast/frontend/internal/wire"
)

const (
	mediaIndex    = "application/vnd.oci.image.index.v1+json"
	mediaManifest = "application/vnd.oci.image.manifest.v1+json"
	mediaArtifact = "application/vnd.kast.baseline.v1"
	mediaConfig   = "application/vnd.kast.baseline.manifest.v1+json"

	storeRootAnnotation = "io.github.amichne.kast.baseline.store-root"
	platformAnnotation  = "io.github.amichne.kast.baseline.platform"

	documentVersion = 2
	maximumDocument = 1 << 20
	maximumConfig   = 64 << 10
	maximumLayers   = 16
)

// part is the collection that holds a digest. A registry has two; a local layout keeps both kinds in one directory.
type part string

const (
	manifests part = "manifests"
	blobs     part = "blobs"
)

// origin is where the bytes of one artifact come from. It checks no digest: named's caller and reader do.
type origin interface {
	// named returns the document that the reference names, or its first maximumDocument+1 bytes.
	named(ctx context.Context) ([]byte, error)
	// open starts the content at offset. A *Failure is final; another error allows a new attempt.
	open(ctx context.Context, kind part, content wire.OciDescriptor, offset int64) (io.ReadCloser, error)
}

// Variant is the layout that a consumer prefers. It selects a candidate; the baseline manifest decides what fits.
type Variant struct{ Platform, StoreRoot string }

// Client opens baselines. Transport carries every request, so the caller owns the proxy and the certificates.
// A zero Transport is http.DefaultTransport, a zero Stall is one minute, and a zero Pause is time.Sleep.
type Client struct {
	Transport http.RoundTripper
	// Stall is how long a request may give no byte before it counts as dropped.
	Stall time.Duration
	Pause func(time.Duration)
	// Credential returns the user and secret for a registry host; false means anonymous.
	Credential func(host string) (user, secret string, ok bool)
}

// Artifact is one selected baseline. Everything after the named document is reached only by digest, so a tag that
// moves later changes nothing. It is safe for concurrent use.
type Artifact struct {
	origin origin
	pause  func(time.Duration)
	digest string
	config []byte
	layers []wire.OciDescriptor
}

// Open resolves the reference once and reads the documents of the best candidate. It returns a *Failure, or the error
// of ctx.
func (c *Client) Open(ctx context.Context, r Reference, want Variant) (*Artifact, error) {
	if !r.usable() {
		return nil, reject(manifestInvalid, "the reference has no tag or sha256 digest")
	}
	a := &Artifact{pause: c.Pause, origin: local{r}}
	if a.pause == nil {
		a.pause = time.Sleep
	}
	if r.directory == "" {
		a.origin = newRegistry(c, r, a.pause)
	}
	raw, err := a.origin.named(ctx)
	if err != nil {
		return nil, err
	}
	if len(raw) > maximumDocument {
		return nil, reject(manifestInvalid, "%s is larger than %d bytes", r, maximumDocument)
	}
	a.digest = digestOf(raw)
	if r.digest != "" && r.digest != a.digest {
		return nil, reject(digestMismatch, "%s answered bytes with the digest %s", r, a.digest)
	}
	manifest, err := a.manifest(ctx, raw, want)
	if err != nil {
		return nil, err
	}
	if a.config, err = a.document(ctx, blobs, manifest.Config, maximumConfig); err != nil {
		return nil, err
	}
	a.layers = manifest.Layers
	return a, nil
}

// manifest reads the named document, which is a manifest or an index that lists one.
func (a *Artifact) manifest(ctx context.Context, raw []byte, want Variant) (manifest wire.OciManifest, err error) {
	var index wire.OciIndex
	if err := json.Unmarshal(raw, &index); err != nil {
		return manifest, malformed(a.digest, err)
	}
	if index.MediaType == mediaIndex {
		chosen, err := choose(index, want)
		if err != nil {
			return manifest, err
		}
		if raw, err = a.document(ctx, manifests, chosen, maximumDocument); err != nil {
			return manifest, err
		}
	}
	if err := json.Unmarshal(raw, &manifest); err != nil {
		return manifest, malformed(digestOf(raw), err)
	}
	return manifest, checkManifest(manifest)
}

func malformed(digest string, err error) error {
	return reject(manifestInvalid, "the document %s is malformed: %.200v", digest, err)
}

// choose returns the exact layout, or else the one of the same platform with the lowest digest, so the order of the
// index decides nothing. The baseline manifest then rejects each component that depends on a path.
func choose(index wire.OciIndex, want Variant) (chosen wire.OciDescriptor, err error) {
	if index.SchemaVersion != documentVersion {
		return chosen, reject(manifestInvalid, "the index has the schema version %d", index.SchemaVersion)
	}
	listed := map[Variant]wire.OciDescriptor{}
	for _, entry := range index.Manifests {
		if entry.Annotations == nil {
			continue
		}
		platform, hasPlatform := (*entry.Annotations)[platformAnnotation]
		storeRoot, hasStoreRoot := (*entry.Annotations)[storeRootAnnotation]
		if !hasPlatform || !hasStoreRoot {
			continue
		}
		if err := checkDescriptor(entry); err != nil {
			return chosen, err
		}
		layout := Variant{Platform: platform, StoreRoot: storeRoot}
		if _, repeated := listed[layout]; repeated {
			return chosen, reject(manifestInvalid, "the index lists the layout %.100q at %.200q twice", platform, storeRoot)
		}
		listed[layout] = entry
	}
	if exact, found := listed[want]; found {
		return exact, nil
	}
	for layout, entry := range listed {
		if layout.Platform == want.Platform && (chosen.Digest == "" || entry.Digest < chosen.Digest) {
			chosen = entry
		}
	}
	if chosen.Digest == "" {
		return chosen, reject(layoutAbsent, "the index lists no baseline for the platform %.100q", want.Platform)
	}
	return chosen, nil
}

// checkManifest admits the manifest of a baseline. The version comes before the parts that a later one can change.
func checkManifest(manifest wire.OciManifest) error {
	switch {
	case manifest.MediaType != mediaManifest || manifest.SchemaVersion != documentVersion:
		return reject(manifestInvalid, "the document has the media type %.100q and the schema version %d, not those of a manifest",
			manifest.MediaType, manifest.SchemaVersion)
	case manifest.ArtifactType != mediaArtifact:
		return reject(unsupportedVersion, "the artifact type is %.100q", manifest.ArtifactType)
	case manifest.Config.MediaType != mediaConfig:
		return reject(unsupportedVersion, "the config media type is %.100q", manifest.Config.MediaType)
	case len(manifest.Layers) == 0 || len(manifest.Layers) > maximumLayers:
		return reject(manifestInvalid, "the manifest has %d layers, not 1 to %d", len(manifest.Layers), maximumLayers)
	}
	seen := map[string]bool{}
	for _, content := range append([]wire.OciDescriptor{manifest.Config}, manifest.Layers...) {
		if err := checkDescriptor(content); err != nil {
			return err
		}
		if seen[content.Digest] {
			return reject(manifestInvalid, "the manifest lists %s twice", content.Digest)
		}
		seen[content.Digest] = true
	}
	return nil
}

func checkDescriptor(content wire.OciDescriptor) error {
	if !digestForm.MatchString(content.Digest) || content.Size < 0 {
		return reject(manifestInvalid, "a descriptor has the digest %.100q and the size %d", content.Digest, content.Size)
	}
	return nil
}

// document reads small content whole.
func (a *Artifact) document(ctx context.Context, kind part, content wire.OciDescriptor, maximum int64) ([]byte, error) {
	if content.Size > maximum {
		return nil, reject(manifestInvalid, "%s has %d bytes, more than %d", content.Digest, content.Size, maximum)
	}
	reader := a.read(ctx, kind, content)
	defer reader.Close()
	return io.ReadAll(reader)
}

func (a *Artifact) read(ctx context.Context, kind part, content wire.OciDescriptor) *reader {
	return &reader{ctx: ctx, origin: a.origin, kind: kind, content: content, hash: sha256.New(), patience: patience{pause: a.pause}}
}

// Digest is that of the document which the reference named, an index or a manifest: the value to pin.
func (a *Artifact) Digest() string { return a.digest }

// Config is the baseline manifest. Its digest is checked; its content is not.
func (a *Artifact) Config() []byte { return bytes.Clone(a.config) }

// Layers are the blobs of the selected manifest, in its order.
func (a *Artifact) Layers() []wire.OciDescriptor { return slices.Clone(a.layers) }

// Blob streams one layer. Its Read ends with io.EOF only when the exact size and digest arrived. Otherwise it ends with
// a *Failure, or with the error of ctx, which must stay open until the last Read. The first request starts at the
// first Read. A dropped connection continues at the same byte.
func (a *Artifact) Blob(ctx context.Context, digest string) (io.ReadCloser, error) {
	for _, layer := range a.layers {
		if layer.Digest == digest {
			return a.read(ctx, blobs, layer), nil
		}
	}
	return nil, reject(manifestInvalid, "the manifest lists no layer %.100q", digest)
}

func digestOf(raw []byte) string {
	sum := sha256.Sum256(raw)
	return digestPrefix + hex.EncodeToString(sum[:])
}
