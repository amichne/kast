package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryOperationFailure
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryService
import io.github.amichne.kast.change.recovery.PrepareAddDeclarationRecoveryResult
import io.github.amichne.kast.change.recovery.RecordAppliedAddDeclarationResult
import io.github.amichne.kast.change.recovery.RecoveryPreparationPort
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileSystems
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class PreparedMutationTest {
    private val fixture = ApplyTestFixture()
    private val paths = MutationPathSyntax(FileSystems.getDefault())

    @Test
    fun `identical bytes from another attempt never supply a preimage`() {
        val prior = attempt()
        val replay = RecoveryPreparationPort { PrepareAddDeclarationRecoveryResult.Prepared(prior.prepared.recovery) }
        assertEquals(
            Refinement.Rejected(
                AddDeclarationApplyFailure.RecoveryEvidence(AddDeclarationRecoveryOperationFailure.ContractViolation)
            ),
            prepare(replay),
        )
    }

    @Test
    fun `an observation and applied record must both belong to this permission`() {
        val first = attempt()
        val second = attempt()
        val rejected = Refinement.Rejected(SourceWriteFailure.OBSERVATION_FAILED)
        assertEquals(rejected, first.prepared.confirm(second.write, first.recorded.recovery))
        assertEquals(rejected, first.prepared.confirm(first.write, second.recorded.recovery))
        val applied = first.prepared.confirm(first.write, first.recorded.recovery).refined()
        assertEquals(first.prepared.authority.expectedPostimage, applied.postimage)
    }

    private fun prepare(recovery: RecoveryPreparationPort) =
        PreparedMutation.prepare(
            request = fixture.request(),
            observed = fixture.observed(),
            paths = paths,
            recovery = recovery,
        )

    private fun attempt(): Attempt {
        val service = AddDeclarationRecoveryService(InMemoryApplyRecoveryStore())
        val prepared = prepare(service).refined()
        val authority = prepared.authority
        val write =
            AppliedSourceWrite.observe(
                    authority,
                    authority.postimageBytesAtIntellijBoundary(),
                    setOf(authority.source.path.value),
                )
                .refined()
        val recorded =
            assertInstanceOf<RecordAppliedAddDeclarationResult.Recorded>(service.recordApplied(prepared.recovery))
        return Attempt(prepared, write, recorded)
    }

    private data class Attempt(
        val prepared: PreparedMutation,
        val write: AppliedSourceWrite,
        val recorded: RecordAppliedAddDeclarationResult.Recorded,
    )
}
