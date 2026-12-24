package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstalledToolInvocation
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InstallationLifecycleTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `shutdown fence admits only the exact request of its installation`() {
        val fixture = productFixture(temporary)
        writeProductRemovalFixture(fixture)
        val root = fixture.installation.parent
        val lifecycle =
            (InstallationLifecycle.admitProduct(
                    root,
                    temporary.toRealPath(),
                    emptyMap(),
                    fixture.runtime.manifest.platform,
                    LifecycleExecution(),
                ) as Refinement.Refined)
                .value
        val fence = root.resolve(SHUTDOWN_FENCE)
        assertEquals(Refinement.Refined(Unit), lifecycle.fenceManagedProduct())
        assertEquals(Refinement.Refined(Unit), lifecycle.fenceManagedProduct())
        Files.writeString(fence, "foreign replacement")
        assertEquals(Refinement.Rejected(ContainerFailure.FENCE_REJECTED), lifecycle.fenceManagedProduct())
        assertEquals("foreign replacement", Files.readString(fence))
    }

    @Test
    fun `PID reuse and foreign command cannot transfer signal authority`() {
        val installation = temporary.resolve("installation")
        val record = InstalledToolInvocation(1, 42, 100)
        val foreign = LifecycleProcessSnapshot(42, 100, "/usr/bin/sleep", listOf("60"))
        assertEquals(
            ShutdownProcessAdmission.Rejected,
            OwnedLifecycleProcess.admit(record, LifecycleProcessObservation.Present(foreign), installation),
        )
        assertEquals(
            ShutdownProcessAdmission.Finished,
            OwnedLifecycleProcess.admit(
                record,
                LifecycleProcessObservation.Present(foreign.copy(startEpochMillis = 101)),
                installation,
            ),
        )
        assertEquals(
            ShutdownProcessAdmission.Rejected,
            OwnedLifecycleProcess.admit(
                record.copy(schemaVersion = 99),
                LifecycleProcessObservation.Absent,
                installation,
            ),
        )
    }
}
