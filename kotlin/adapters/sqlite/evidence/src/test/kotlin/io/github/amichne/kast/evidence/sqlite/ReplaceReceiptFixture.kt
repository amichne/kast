package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.LiveAppliedSourceWrite
import io.github.amichne.kast.change.apply.LiveMutationAttemptStore
import io.github.amichne.kast.change.apply.LiveMutationAuthority
import io.github.amichne.kast.change.apply.LiveMutationCandidate
import io.github.amichne.kast.change.apply.LiveMutationPreparation
import io.github.amichne.kast.change.apply.ObservedMutationSource
import io.github.amichne.kast.change.apply.SourceWriteAccess
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationClaim
import io.github.amichne.kast.change.contract.LiveChangePlanIssuance
import io.github.amichne.kast.change.contract.LiveReplaceBodyPlanCodec
import io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.PreparedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.RecordAppliedAddDeclarationResult
import io.github.amichne.kast.change.recovery.RecoveryPreparationPort
import io.github.amichne.kast.change.verify.CompleteLiveReplaceBodyVerification
import io.github.amichne.kast.change.verify.LiveReplaceBodyVerificationInput
import io.github.amichne.kast.change.verify.ProjectedBodyVerification
import io.github.amichne.kast.change.verify.ReceiptCodec
import io.github.amichne.kast.change.verify.VerifiedLiveReplaceBodyReceipt
import io.github.amichne.kast.change.verify.VerifiedReplaceBodyPostimage
import io.github.amichne.kast.diagnostic.contract.DiagnosticBatch
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilation
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import io.github.amichne.kast.workspace.contract.assumedImported
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.assertInstanceOf

internal enum class RetirementWindow {
    CLAIM,
    PREPARE,
}

/** Real plan, claim, journal and issuance with fixture source bytes, compiler facts and reference encoding. */
internal class ReplaceReceiptFixture(private val stores: SqliteHostedChangeStores) {
    private val plan =
        LiveReplaceBodyPlanCodec.decode(
                checkNotNull(javaClass.getResource("/live-replace-body-plan-v1.json")).readText().trim()
            )
            .valueOrFail()
    private val basis = plan.basis.observation

    /** The exact bytes the verified write leaves in the source. */
    val postimage: ByteArray
        get() = plan.preservation.postimage.toByteArray()

    private val owner = MovingLiveReadAuthorityFixture(basis.reference.workspaceRoot, UUID(0L, 1L))

    @OptIn(ReceiptCodec::class)
    fun verified(): VerifiedLiveReplaceBodyReceipt {
        val authority = claimed()
        val postimage = plan.preservation.postimage
        val write =
            LiveAppliedSourceWrite.observe(
                    authority,
                    postimage.toByteArray(),
                    setOf(plan.target.file.path.value),
                )
                .valueOrFail()
        val recovery =
            assertInstanceOf<RecordAppliedAddDeclarationResult.Recorded>(
                    AppliedAddDeclarationRecovery.persist(authority.recovery, stores.journal)
                )
                .recovery
        val verified = verify(write)
        val projection =
            ProjectedBodyVerification.project(verified) { selector ->
                    assertSame(verified.freshReference, selector)
                    Refinement.Refined("exact:v1:fixture-body")
                }
                .valueOrFail()
        return VerifiedLiveReplaceBodyReceipt.admit(write, recovery, projection).valueOrFail()
    }

    private fun claimed(): LiveMutationAuthority {
        assertInstanceOf<LiveChangePlanIssuance.Issued>(stores.plans.issuePlan(plan))
        val preparation =
            LiveMutationAuthority.prepare(
                candidate(),
                stores.attempts,
                RecoveryPreparationPort { PreparedAddDeclarationRecovery.persist(it, stores.journal) },
            )
        return assertInstanceOf<LiveMutationPreparation.Ready>(preparation).authority
    }

    fun interrupt(
        window: RetirementWindow,
        expected: LiveMutationPreparation = LiveMutationPreparation.Withheld,
    ): ChangePlanIdentity {
        val issued = assertInstanceOf<LiveChangePlanIssuance.Issued>(stores.plans.issuePlan(plan))
        val claims =
            object : LiveMutationAttemptStore by stores.attempts {
                override fun claimApplication(identity: ChangePlanIdentity): LiveChangeApplicationClaim =
                    stores.attempts.claimApplication(identity).also {
                        if (window == RetirementWindow.CLAIM) owner.retire()
                    }
            }
        val journal = RecoveryPreparationPort { input ->
            PreparedAddDeclarationRecovery.persist(input, stores.journal).also {
                if (window == RetirementWindow.PREPARE) owner.retire()
            }
        }
        val result = LiveMutationAuthority.prepare(candidate(), claims, journal)
        assertSame(expected, result)
        return issued.identity
    }

    private fun candidate(): LiveMutationCandidate {
        var current = owner.admit()
        repeat(6) { current = owner.advance() }
        assertEquals(basis.reference, current.reference)
        val observed =
            ObservedMutationSource.capture(
                    plan.target.file,
                    plan.preservation.preimage.toByteArray(),
                    SourceWriteAccess.Writable,
                )
                .valueOrFail()
        return LiveMutationCandidate(plan = plan, current = current, model = basis.model, observed = observed)
    }

    private fun verify(write: LiveAppliedSourceWrite): CompleteLiveReplaceBodyVerification {
        val current = owner.advance()
        val scope =
            DiagnosticScope.fromCanonicalPaths(current, listOf(Path.of(plan.target.file.path.value))).valueOrFail()
        val diagnostics = DiagnosticCompilation.complete(DiagnosticBatch.empty(scope))
        val postimage =
            VerifiedReplaceBodyPostimage.admit(
                    plan.preservation,
                    plan.preservation.postimage,
                    write.content,
                )
                .valueOrFail()
        val selector =
            SymbolSelector.issue(
                lease = current,
                scope = plan.target.scope,
                evidence = updatedEvidence(),
                constraints = plan.target.constraints,
            )
        return CompleteLiveReplaceBodyVerification.admit(
                plan,
                LiveReplaceBodyVerificationInput(
                    authority = current,
                    model = basis.model,
                    postimage = postimage,
                    anchor = selector,
                    diagnostics =
                        DiagnosticCheckResult.Complete(diagnostics.batch, diagnostics.coverage, assumedImported),
                ),
            )
            .valueOrFail()
    }

    private fun updatedEvidence(): CompilerGroundedSymbolEvidence {
        val original = plan.target.evidence
        return CompilerGroundedSymbolEvidence.fromBoundary(
                file = original.file,
                rawStartInclusive = original.range.startInclusive,
                rawEndExclusive = plan.preservation.postimage.trimEnd().length,
                rawName = "service",
                rawQualifiedIdentity = "sample.service",
                kind = original.kind,
                signature = original.signature,
            )
            .valueOrFail()
    }

    private fun <T, F> Refinement<T, F>.valueOrFail(): T = assertInstanceOf<Refinement.Refined<T>>(this).value
}
