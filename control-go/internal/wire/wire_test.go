package wire

import (
	"go/ast"
	"go/parser"
	"go/token"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// handWritten lists the struct types that still declare a JSON shape beside its other owner. Generate a shape that the
// JVM shares from its Kotlin serializer, then delete its line here. Do not add a line for a shape that the JVM shares.
const handWritten = "testdata/hand_written_shapes.txt"

// The Go compiler rejects a consumer that does not agree with a generated type. These two rules keep a consumer from
// going around that type.
func TestNoPackageDeclaresAnotherShapeOrSkipsAConstructor(t *testing.T) {
	recorded, err := os.ReadFile(handWritten)
	if err != nil {
		t.Fatal(err)
	}
	shapes, literals := inspect(t, "..")
	if want := strings.Fields(string(recorded)); !slices.Equal(shapes, want) {
		for _, shape := range shapes {
			if !slices.Contains(want, shape) {
				t.Errorf("%s declares a JSON shape by hand; generate it with GoContracts.kt", shape)
			}
		}
		for _, shape := range want {
			if !slices.Contains(shapes, shape) {
				t.Errorf("%s declares no JSON shape now; delete its line from %s", shape, handWritten)
			}
		}
		if !t.Failed() {
			t.Errorf("sort %s without duplicates", handWritten)
		}
	}
	for _, literal := range literals {
		t.Errorf("%s: a literal can omit a required field; call the constructor", literal)
	}
}

func TestTheRulesFindEachForbiddenForm(t *testing.T) {
	directory := t.TempDir()
	source := `package reader
import "github.com/amichne/kast/frontend/internal/wire"
type plain struct{ Name string }
type second struct { Name string ` + "`json:\"name\"`" + ` }
func f() {
	var partial struct { Name string ` + "`json:\"name\"`" + ` }
	_ = []wire.PayloadFile{}
	_ = wire.PublicFrontendCatalogDocumentVersions{SchemaVersion: 1}
	_, _ = partial, wire.PayloadFile{Path: "bin/kast"}
}
`
	if err := os.WriteFile(filepath.Join(directory, "reader.go"), []byte(source), 0o600); err != nil {
		t.Fatal(err)
	}
	shapes, literals := inspect(t, directory)
	if want := []string{"reader.go:f", "reader.go:second"}; !slices.Equal(shapes, want) {
		t.Errorf("shapes %v, want %v", shapes, want)
	}
	if len(literals) != 1 || !strings.HasSuffix(literals[0], "reader.go:9:18") {
		t.Errorf("literals %v, want the one PayloadFile literal", literals)
	}
}

// inspect returns each file and declaration outside this package that tags a struct field for JSON, and the position
// of each struct literal of a generated type that has a constructor.
func inspect(t *testing.T, root string) (shapes, literals []string) {
	t.Helper()
	constructed := constructors(t)
	positions := token.NewFileSet()
	err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if entry.IsDir() && entry.Name() == "wire" {
			return filepath.SkipDir
		}
		if filepath.Ext(path) != ".go" {
			return nil
		}
		file, err := parser.ParseFile(positions, path, nil, parser.SkipObjectResolution)
		if err != nil {
			return err
		}
		relative, _ := filepath.Rel(root, path)
		for _, declaration := range file.Decls {
			for name, node := range named(declaration) {
				ast.Inspect(node, func(node ast.Node) bool {
					switch node := node.(type) {
					case *ast.Field:
						if node.Tag != nil && strings.Contains(node.Tag.Value, `json:"`) {
							shapes = append(shapes, filepath.ToSlash(relative)+":"+name)
						}
					case *ast.CompositeLit:
						if selector, ok := node.Type.(*ast.SelectorExpr); ok && constructed[selector.Sel.Name] {
							if owner, ok := selector.X.(*ast.Ident); ok && owner.Name == "wire" {
								literals = append(literals, positions.Position(node.Pos()).String())
							}
						}
					}
					return true
				})
			}
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	slices.Sort(shapes)
	return slices.Compact(shapes), literals
}

func named(declaration ast.Decl) map[string]ast.Node {
	nodes := map[string]ast.Node{}
	switch declaration := declaration.(type) {
	case *ast.FuncDecl:
		nodes[declaration.Name.Name] = declaration
	case *ast.GenDecl:
		for _, spec := range declaration.Specs {
			switch spec := spec.(type) {
			case *ast.TypeSpec:
				nodes[spec.Name.Name] = spec
			case *ast.ValueSpec:
				nodes[spec.Names[0].Name] = spec
			}
		}
	}
	return nodes
}

// constructors returns each generated type that has a New function.
func constructors(t *testing.T) map[string]bool {
	t.Helper()
	file, err := parser.ParseFile(token.NewFileSet(), "contracts.go", nil, parser.SkipObjectResolution)
	if err != nil {
		t.Fatal(err)
	}
	found := map[string]bool{}
	for _, declaration := range file.Decls {
		if function, ok := declaration.(*ast.FuncDecl); ok {
			found[strings.TrimPrefix(function.Name.Name, "New")] = true
		}
	}
	return found
}
