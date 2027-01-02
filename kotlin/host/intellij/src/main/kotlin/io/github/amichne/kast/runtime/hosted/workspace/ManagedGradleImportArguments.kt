package io.github.amichne.kast.runtime.hosted.workspace

/**
 * Gradle arguments of every managed import; a change to them invalidates a saved imported model. The Android Gradle
 * plugin reads the last one: it then reports an error in the build, such as a library that does not resolve, and still
 * gives the model. Without it, one such error takes the whole module out of the import.
 */
internal const val MANAGED_GRADLE_IMPORT_ARGUMENTS =
    "-Dorg.gradle.isolated-projects=false -Didea.gradle.download.sources.force=false " +
        "-Pandroid.injected.build.model.v2=true"

/**
 * The facts that Kast adds to the imported model of IDEA. Raise it when an import gives other facts for the same build,
 * because an upgrade of Kast otherwise keeps a saved model without them. Raise it also when an older Kast could use a
 * model that this one refuses. Revision 3 marks the model of an archive, which revision 2 does not compare. Revision 4
 * names the files that the build read.
 */
internal const val MANAGED_GRADLE_IMPORT_REVISION = 4
