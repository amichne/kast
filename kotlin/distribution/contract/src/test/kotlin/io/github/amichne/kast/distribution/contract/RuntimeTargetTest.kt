package io.github.amichne.kast.distribution.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RuntimeTargetTest {
    @Test
    fun `only supported OS and CPU pairs select a Host process`() {
        for (arch in listOf("x86_64", "amd64")) {
            assertEquals(Refinement.Refined(RuntimeTarget.MACOS_X64), RuntimeTarget.select("Mac OS X", arch))
            assertEquals(Refinement.Refined(RuntimeTarget.LINUX_X64), RuntimeTarget.select("Linux", arch))
        }
        for (arch in listOf("arm64", "aarch64")) {
            assertEquals(Refinement.Refined(RuntimeTarget.MACOS_ARM64), RuntimeTarget.select("Mac OS X", arch))
            assertEquals(Refinement.Refined(RuntimeTarget.LINUX_ARM64), RuntimeTarget.select("Linux", arch))
        }
        for ((system, cpu) in listOf("Linux" to "riscv64", "Windows" to "amd64", "" to "", "Macau" to "arm64")) {
            assertEquals(Refinement.Rejected(UnsupportedTarget), RuntimeTarget.select(system, cpu))
        }
    }
}
