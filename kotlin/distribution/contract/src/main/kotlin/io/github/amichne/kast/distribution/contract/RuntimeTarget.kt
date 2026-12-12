package io.github.amichne.kast.distribution.contract

import io.github.amichne.kast.kernel.Refinement

/** Installation and process launch interpret the JVM platform identifiers identically. */
enum class RuntimeTarget {
    LINUX_X64,
    LINUX_ARM64,
    MACOS_X64,
    MACOS_ARM64;

    companion object {
        fun select(system: String, architecture: String): Refinement<RuntimeTarget, UnsupportedTarget> =
            when (system) {
                "Linux" -> selectCpu(architecture, LINUX_X64, LINUX_ARM64)
                "Mac OS X",
                "macOS" -> selectCpu(architecture, MACOS_X64, MACOS_ARM64)
                else -> Refinement.Rejected(UnsupportedTarget)
            }

        private fun selectCpu(architecture: String, x64: RuntimeTarget, arm64: RuntimeTarget) =
            when (architecture) {
                "amd64",
                "x86_64" -> Refinement.Refined(x64)
                "aarch64",
                "arm64" -> Refinement.Refined(arm64)
                else -> Refinement.Rejected(UnsupportedTarget)
            }
    }
}

data object UnsupportedTarget
