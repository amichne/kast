package frontend

import (
	"os"
	"testing"
)

var loadedCatalog *Catalog

func BenchmarkInstalledCatalog(b *testing.B) {
	root := os.Getenv("STUDY_INSTALL")
	reference, err := os.ReadFile(os.Getenv("STUDY_HELP"))
	if err != nil {
		b.Fatal(err)
	}
	check := func(c *Catalog) {
		text, ok := c.Help([]string{"query", "--help"})
		if !ok || text != string(reference) {
			b.Fatal("unexpected help")
		}
	}
	c, err := LoadCatalog(root)
	if err != nil {
		b.Fatal(err)
	}
	check(c)
	b.ReportAllocs()
	for b.Loop() {
		loadedCatalog, err = LoadCatalog(root)
		if err != nil {
			b.Fatal(err)
		}
	}
	check(loadedCatalog)
}
