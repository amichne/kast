package frontend

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/amichne/kast/frontend/internal/wire"
)

func writeCatalog(t *testing.T, root string, document map[string]any) {
	t.Helper()
	encoded, err := json.Marshal(document)
	if err != nil {
		t.Fatal(err)
	}
	writeCatalogBytes(t, root, encoded)
}

func writeCatalogBytes(t *testing.T, root string, encoded []byte) {
	t.Helper()
	if err := os.MkdirAll(filepath.Join(root, "share", "kast"), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "share", "kast", "frontend.json"), encoded, 0o600); err != nil {
		t.Fatal(err)
	}
}

func validCatalog() map[string]any {
	return map[string]any{
		"schemaVersion":      2,
		"invocationProtocol": 1,
		"socket":             "state/run/c.sock",
		"socketAlias": map[string]any{
			"maximumPathBytes": 102, "directory": "/tmp", "prefix": "kast-uds-", "digestCharacters": 32,
		},
		"handshakeMilliseconds": 10000,
		"publicNamespaces":      []string{"query", "describe"},
		"control": map[string]any{
			"mainClass":       "io.github.amichne.kast.cli.KastControlMain",
			"classPath":       []string{"lib/kast-cli.jar", "lib/kotlin-stdlib.jar"},
			"javaHomes":       map[string]string{platform(): "host/jbr"},
			"sharedArchive":   "lib/control.jsa",
			"archiveTraining": []string{"--internal-entrypoint=management", "--help"},
		},
		"exits": map[string]int{
			"COMPLETE": 0, "DEFECT": 1, "INPUT": 2, "WORKSPACE": 3, "RUNTIME": 4, "IO": 5, "PROTOCOL": 6,
			"BOOTSTRAP": 9, "SEMANTIC": 10, "DELIVERY": 11, "ELAPSED": 124, "INTERRUPTED": 130, "TERMINATED": 143,
		},
		"help": []map[string]any{{"arguments": []string{"query", "--help"}, "text": "kast query"}},
	}
}

func catalogFailure(t *testing.T, err error) CatalogFailure {
	t.Helper()
	var failure *CatalogError
	if !errors.As(err, &failure) {
		t.Fatalf("expected a catalog failure, got %v", err)
	}
	return failure.Failure
}

func TestVersionsAreAdmittedBeforeAnyOtherField(t *testing.T) {
	root := t.TempDir()
	document := validCatalog()
	document["schemaVersion"] = 3
	document["socket"] = "/absolute/elsewhere"
	document["exits"] = "not a table"
	writeCatalog(t, root, document)
	_, err := LoadCatalog(root)
	if got := catalogFailure(t, err); got != CatalogIncompatible {
		t.Fatalf("expected incompatibility to win over shape failures, got %v", got)
	}
	if status := err.(*CatalogError).Status(); status != protocolStatus {
		t.Fatalf("incompatibility status = %d", status)
	}
}

func TestOnlyReadableVersionsOverrideShapeFailures(t *testing.T) {
	for _, test := range []struct {
		name string
		raw  string
		want CatalogError
	}{
		{"new protocol", `{"help":false,"schemaVersion":2,"invocationProtocol":4}`,
			CatalogError{Failure: CatalogIncompatible, SchemaVersion: 2, InvocationProtocol: 4}},
		{"current protocol", `{"help":false,"schemaVersion":2,"invocationProtocol":1}`,
			CatalogError{Failure: CatalogMalformed}},
		{"unreadable version", `{"schemaVersion":"next","invocationProtocol":4}`,
			CatalogError{Failure: CatalogMalformed}},
		{"invalid syntax", `{"schemaVersion":3,"invocationProtocol":4} trailing`,
			CatalogError{Failure: CatalogMalformed}},
	} {
		t.Run(test.name, func(t *testing.T) {
			root := t.TempDir()
			writeCatalogBytes(t, root, []byte(test.raw))
			_, err := LoadCatalog(root)
			var got *CatalogError
			if !errors.As(err, &got) || *got != test.want {
				t.Fatalf("got %#v, want %#v", err, test.want)
			}
		})
	}
}

func TestCatalogByteLimitCountsTrailingWhitespace(t *testing.T) {
	root := t.TempDir()
	raw, err := json.Marshal(validCatalog())
	if err != nil {
		t.Fatal(err)
	}
	padded := append(raw, bytes.Repeat([]byte(" "), maximumCatalogBytes-len(raw)+1)...)
	writeCatalogBytes(t, root, padded[:maximumCatalogBytes])
	if _, err := LoadCatalog(root); err != nil {
		t.Fatalf("catalog at the byte limit: %v", err)
	}
	writeCatalogBytes(t, root, padded)
	if _, err := LoadCatalog(root); catalogFailure(t, err) != CatalogMalformed {
		t.Fatalf("catalog over the byte limit: %v", err)
	}
}

func TestPathsMustStayBeneathTheRoot(t *testing.T) {
	for _, field := range []string{"socket"} {
		root := t.TempDir()
		document := validCatalog()
		document[field] = "../outside/c.sock"
		writeCatalog(t, root, document)
		if _, err := LoadCatalog(root); catalogFailure(t, err) != CatalogMalformed {
			t.Fatalf("%s escaping the root was admitted", field)
		}
	}
}

func TestEveryStatusTheFrontendEmitsIsRequired(t *testing.T) {
	for _, name := range requiredStatuses {
		root := t.TempDir()
		document := validCatalog()
		exits := map[string]int{}
		for key, value := range document["exits"].(map[string]int) {
			if key != name {
				exits[key] = value
			}
		}
		document["exits"] = exits
		writeCatalog(t, root, document)
		if _, err := LoadCatalog(root); catalogFailure(t, err) != CatalogMalformed {
			t.Fatalf("catalog without %s was admitted", name)
		}
	}
}

func TestAdditiveMetadataKeepsAnUnchangedFrontendWorking(t *testing.T) {
	root := t.TempDir()
	document := validCatalog()
	document["completion"] = map[string]any{"version": 1}
	document["help"] = append(document["help"].([]map[string]any),
		map[string]any{"arguments": []string{"impact", "--help"}, "text": "kast impact", "since": "a newer coordinator"})
	writeCatalog(t, root, document)
	catalog, err := LoadCatalog(root)
	if err != nil {
		t.Fatal(err)
	}
	if text, ok := catalog.Help([]string{"impact", "--help"}); !ok || text != "kast impact" {
		t.Fatalf("added help entry unavailable: %q %v", text, ok)
	}
}

func TestHelpMatchesOnlyExactArgumentVectors(t *testing.T) {
	root := t.TempDir()
	writeCatalog(t, root, validCatalog())
	catalog, err := LoadCatalog(root)
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := catalog.Help([]string{"query", "--help"}); !ok {
		t.Fatal("exact help vector missed")
	}
	for _, near := range [][]string{{"query", "--help", "--json"}, {"query"}, {"--help", "query"}} {
		if _, ok := catalog.Help(near); ok {
			t.Fatalf("%v was answered locally instead of by the coordinator", near)
		}
	}
}

func TestMissingTransportBoundsAreMalformed(t *testing.T) {
	for _, field := range []string{"handshakeMilliseconds", "control", "socketAlias"} {
		root := t.TempDir()
		document := validCatalog()
		delete(document, field)
		writeCatalog(t, root, document)
		if _, err := LoadCatalog(root); catalogFailure(t, err) != CatalogMalformed {
			t.Fatalf("catalog without %s was admitted", field)
		}
	}
}

func TestAClassPathOutsideTheInstallationIsMalformed(t *testing.T) {
	for _, entry := range []string{"/elsewhere/kast.jar", "../kast.jar", "lib/kast.class"} {
		root := t.TempDir()
		document := validCatalog()
		document["control"].(map[string]any)["classPath"] = []string{entry}
		writeCatalog(t, root, document)
		if _, err := LoadCatalog(root); catalogFailure(t, err) != CatalogMalformed {
			t.Fatalf("class path entry %q was admitted", entry)
		}
	}
}

// The fixed bootstrap statuses must equal the coordinator's published table. The acceptance run supplies the catalog
// generated by :cli:generateFrontendCatalog; without it this comparison is missing evidence and is reported as a skip.
func TestFixedStatusesMatchTheGeneratedCatalog(t *testing.T) {
	path := os.Getenv("KAST_FRONTEND_CATALOG")
	if path == "" {
		t.Skip("KAST_FRONTEND_CATALOG names no generated catalog")
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var document wire.PublicFrontendCatalogDocument
	if err := json.Unmarshal(raw, &document); err != nil {
		t.Fatal(err)
	}
	if document.SchemaVersion != wire.PublicFrontendCatalogSchemaVersion || document.InvocationProtocol != wire.PublicInvocationProtocolVersion {
		t.Fatalf("generated catalog speaks schema %d protocol %d", document.SchemaVersion, document.InvocationProtocol)
	}
	for name, status := range map[string]int{"INPUT": inputStatus, "RUNTIME": runtimeStatus, "PROTOCOL": protocolStatus,
		"BOOTSTRAP": bootstrapStatus, "INTERRUPTED": interruptedStatus, "TERMINATED": terminatedStatus} {
		if document.Exits[name] != status {
			t.Fatalf("fixed status %s diverges from %v", name, document.Exits)
		}
	}
	for _, name := range requiredStatuses {
		if _, ok := document.Exits[name]; !ok {
			t.Fatalf("generated catalog lacks %s", name)
		}
	}
	if document.HandshakeMilliseconds <= 0 {
		t.Fatalf("generated catalog lacks transport bounds: %d", document.HandshakeMilliseconds)
	}
}
