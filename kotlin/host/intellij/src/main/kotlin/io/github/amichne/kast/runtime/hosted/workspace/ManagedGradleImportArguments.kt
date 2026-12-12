package io.github.amichne.kast.runtime.hosted.workspace

/** Gradle arguments of every managed import; a change to them invalidates a saved imported model. */
internal const val MANAGED_GRADLE_IMPORT_ARGUMENTS =
    "-Dorg.gradle.isolated-projects=false -Didea.gradle.download.sources.force=false"
