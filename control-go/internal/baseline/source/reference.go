package source

import (
	"regexp"
	"strings"
	"unicode"
)

const (
	localScheme   = "oci:"
	digestPrefix  = "sha256:"
	maximumName   = 255
	referenceForm = "use HOST/NAME:TAG, HOST/NAME@sha256:HEX, oci:DIRECTORY or oci:DIRECTORY@sha256:HEX"
)

var (
	hostForm   = regexp.MustCompile(`^[a-z0-9]+((\.|-+)[a-z0-9]+)*(:[0-9]{1,5})?$`)
	nameForm   = regexp.MustCompile(`^[a-z0-9]+((\.|_|__|-+)[a-z0-9]+)*(/[a-z0-9]+((\.|_|__|-+)[a-z0-9]+)*)*$`)
	tagForm    = regexp.MustCompile(`^[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$`)
	digestForm = regexp.MustCompile(`^sha256:[0-9a-f]{64}$`)
)

// InvalidReference is a text that names no baseline. It is not an observation of one, so it is not a Failure. The text
// itself is left out of the message, because a person can paste a credential into it.
type InvalidReference struct{ Detail string }

func (e *InvalidReference) Error() string { return "invalid baseline reference: " + e.Detail }

// Reference names one baseline: a registry repository with a tag or a digest, or a local directory.
type Reference struct {
	host, name, tag string
	directory       string
	digest          string
}

// Parse admits "HOST/NAME:TAG", "HOST/NAME@sha256:HEX", "oci:DIRECTORY" and "oci:DIRECTORY@sha256:HEX".
// A registry reference has no default host and no default tag.
func Parse(text string) (Reference, error) {
	// A repository's policy can hold the reference, and a line break would forge a line of the report.
	if strings.ContainsFunc(text, unicode.IsControl) {
		return Reference{}, &InvalidReference{"it holds a control character; " + referenceForm}
	}
	if directory, local := strings.CutPrefix(text, localScheme); local {
		return parseLocal(directory)
	}
	host, rest, _ := strings.Cut(text, "/")
	// Without this rule, the first part of "owner/name:tag" would become a host.
	if !hostForm.MatchString(host) || (!strings.ContainsAny(host, ".:") && host != "localhost") {
		return Reference{}, &InvalidReference{"it does not start with a registry host; " + referenceForm}
	}
	reference := Reference{host: host}
	if name, digest, pinned := strings.Cut(rest, "@"); pinned {
		reference.name, reference.digest = name, digest
	} else {
		reference.name, reference.tag, _ = strings.Cut(rest, ":")
	}
	switch {
	case len(reference.name) > maximumName || !nameForm.MatchString(reference.name):
		return Reference{}, &InvalidReference{"the repository name is not valid; " + referenceForm}
	case reference.digest == "" && !tagForm.MatchString(reference.tag), !reference.usable():
		return Reference{}, &InvalidReference{"it has no valid tag or sha256 digest; " + referenceForm}
	}
	return reference, nil
}

func parseLocal(text string) (Reference, error) {
	reference := Reference{directory: text}
	// A last part such as "@sha512:..." is a digest that this package cannot check, not a part of the directory name.
	if at := strings.LastIndex(text, "@"); at >= 0 && strings.Contains(text[at:], ":") && !strings.Contains(text[at:], "/") {
		reference.directory, reference.digest = text[:at], text[at+1:]
	}
	// An address is no directory. It can also hold a credential, which String would then repeat.
	if reference.directory == "" || strings.Contains(reference.directory, "://") || !reference.usable() {
		return Reference{}, &InvalidReference{"it names no directory, or its digest is not sha256; " + referenceForm}
	}
	return reference, nil
}

// usable reports whether the reference names something and its digest, if any, can be checked. The zero value and an
// At with another algorithm are not usable.
func (r Reference) usable() bool {
	return (r.directory != "" || r.name != "") &&
		(digestForm.MatchString(r.digest) || (r.digest == "" && (r.directory != "" || r.tag != "")))
}

// Pinned reports whether the reference selects fixed bytes. A digest does. A local directory does also, because the
// person named the bytes on their own disk.
func (r Reference) Pinned() bool { return r.digest != "" || r.directory != "" }

// Digest is the digest that the reference names, or an empty string.
func (r Reference) Digest() string { return r.digest }

// Mutable reports a local directory without a digest.
func (r Reference) Mutable() bool { return r.directory != "" && r.digest == "" }

func (r Reference) String() string {
	text := r.host + "/" + r.name
	switch {
	case r.directory != "":
		text = localScheme + r.directory
	case r.digest == "":
		text += ":" + r.tag
	}
	if r.digest != "" {
		text += "@" + r.digest
	}
	return text
}

// At is the same repository or directory at one digest, such as Artifact.Digest. Open rejects another digest form.
func (r Reference) At(digest string) Reference {
	r.tag, r.digest = "", digest
	return r
}
