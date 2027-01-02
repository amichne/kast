package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.kernel.Refinement

/** The path of a Gradle project in its build, such as `:` or `:app:core`. */
@JvmInline
value class GradleProjectPath private constructor(val value: String) {
    companion object {
        /**
         * Accepts each project name that Gradle accepts, so a name can hold a space or a letter outside ASCII. Gradle
         * reserves the characters that a file name cannot hold on each system. A control character has no use in a name
         * and would break a line of output.
         */
        fun parse(raw: String): Refinement<GradleProjectPath, GradleProjectPathFailure> {
            if (raw == ROOT) return Refinement.Refined(GradleProjectPath(raw))
            val names = raw.removePrefix(ROOT).split(':')
            return if (!raw.startsWith(ROOT) || !names.all(::isProjectName))
                Refinement.Rejected(GradleProjectPathFailure.INVALID)
            else Refinement.Refined(GradleProjectPath(raw))
        }

        private fun isProjectName(name: String): Boolean =
            name.isNotBlank() && name.none { it in RESERVED || it.isISOControl() }

        private const val ROOT = ":"
        private const val RESERVED = "/\\<>\"?*|"
    }
}

enum class GradleProjectPathFailure {
    INVALID
}
