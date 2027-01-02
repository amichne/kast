package baseline

import (
	"github.com/amichne/kast/frontend/internal/baseline/archive"
	"github.com/amichne/kast/frontend/internal/wire"
)

const (
	mediaGradle = "application/vnd.kast.baseline.gradle.v1.tar+gzip"
	mediaIndex  = "application/vnd.kast.baseline.index.v1.zip"
)

// gradleComponents are the parts of a Gradle home that a baseline can hold, each after those that it needs.
var gradleComponents = []wire.BaselineComponentKind{
	wire.BaselineComponentKindGradleDistribution, wire.BaselineComponentKindGradleModules,
	wire.BaselineComponentKindGradleGeneratedJars, wire.BaselineComponentKindGradleJdks,
	wire.BaselineComponentKindGradleTransforms, wire.BaselineComponentKindGradleBuildCache,
}

func mediaType(kind wire.BaselineComponentKind) string {
	if kind == wire.BaselineComponentKindWorkspaceIndex {
		return mediaIndex
	}
	return mediaGradle
}

// selection is the archive form of a Gradle component. The index has none, and select rejects it.
func selection(kind wire.BaselineComponentKind, gradleVersion string) (archive.Selection, error) {
	var component archive.Component
	switch kind {
	case wire.BaselineComponentKindGradleDistribution:
		component = archive.Distribution
	case wire.BaselineComponentKindGradleModules:
		component = archive.Modules
	case wire.BaselineComponentKindGradleGeneratedJars:
		component = archive.GeneratedJars
	case wire.BaselineComponentKindGradleJdks:
		component = archive.Jdks
	case wire.BaselineComponentKindGradleTransforms:
		component = archive.Transforms
	case wire.BaselineComponentKindGradleBuildCache:
		component = archive.BuildCache
	case wire.BaselineComponentKindWorkspaceIndex:
	}
	return archive.Select(component, gradleVersion)
}
