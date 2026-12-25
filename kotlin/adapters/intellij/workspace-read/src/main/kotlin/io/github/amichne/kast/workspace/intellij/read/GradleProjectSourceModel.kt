package io.github.amichne.kast.workspace.intellij.read

/** How much of one Gradle project's source the Gradle import describes. */
internal enum class GradleProjectSourceModel {
    /** Each source set that the build compiles is in the imported model, so another directory holds no source of it. */
    WHOLE,

    /**
     * A multiplatform project. The import has no source set for a target that it cannot read on this machine, such as
     * an Apple target on Linux or an Android target.
     */
    MULTIPLATFORM,
}
