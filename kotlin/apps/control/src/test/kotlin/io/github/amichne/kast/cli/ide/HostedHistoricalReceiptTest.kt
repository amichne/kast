package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.coordinator.ide.HostDescriptor
import io.github.amichne.kast.coordinator.ide.HostDocuments
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.coordinator.ide.HostedMutationOperation
import io.github.amichne.kast.coordinator.ide.HostedPlanIdentity
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeBindingComparison
import io.github.amichne.kast.protocol.contract.ChangeBindingScope
import io.github.amichne.kast.protocol.contract.ChangeFilePreview
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewKind
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewSet
import io.github.amichne.kast.protocol.contract.ChangePreviewDiff
import io.github.amichne.kast.protocol.contract.ChangePreviewPath
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRecoveryDocumentState
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireEncoding
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.nio.file.FileSystems
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostedHistoricalReceiptTest {
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val current =
        HostDescriptor(
            (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )
    private val historical = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val changes =
        ChangeFilePreviewSet.admit(
                listOf(
                    ChangeFilePreview(
                        ChangePreviewPath.parse("src/Target.kt").refined(),
                        ChangeFilePreviewKind.UPDATE,
                        ChangePreviewDiff.parse("+fun added() = Unit").refined(),
                    )
                )
            )
            .refined()
    private val identity = "plan:${"a".repeat(64)}"

    private fun operation(kind: HostedMutationOperation): HostOperation.Mutation {
        val request =
            when (kind) {
                HostedMutationOperation.CHANGE_APPLY ->
                    canonicalCliRequestPreparers().changeApply.prepare(ChangeApplyRequest(text(identity)))
                HostedMutationOperation.CHANGE_RECOVER ->
                    canonicalCliRequestPreparers().changeRecover.prepare(ChangeRecoverRequest(text(identity)))
            }
                as OperationPreparation.Prepared
        return HostOperation.Mutation.admit(
                request = request.request,
                kind = kind,
                identity = HostedPlanIdentity.parse(identity).refined(),
            )
            .refined()
    }

    private fun live(path: String, owner: UUID) =
        EvidenceBasis.Live(
            ReadRootSyntax(FileSystems.getDefault())
                .decode(
                    workspaceRoot = path,
                    host = owner,
                    epoch = 2,
                    contentView = LiveReadContentView.SAVED_PSI_COMMITTED,
                    version = 1,
                )
                .refined()
        )

    @Test
    fun `interrupted durable attempt is historical recovery evidence after owner restart`() {
        val result =
            ChangeApplyResult.RecoveryRequired(text(identity), changes, ChangeApplyRecoveryReason.ATTEMPT_INTERRUPTED)
        val raw =
            CanonicalOperationWireBindings.changeApply
                .encodeOutcome(
                    OperationOutcome.Qualified(
                        EvidenceEnvelope(CanonicalOperation.CHANGE_APPLY.id, live("/workspace", historical), result),
                        io.github.amichne.kast.protocol.contract.ChangeApplyQualification.RECOVERY_REQUIRED,
                    )
                )
                .encoded()
        assertTrue(
            HostDocuments.response(
                raw = raw,
                root = root,
                operation = operation(HostedMutationOperation.CHANGE_APPLY),
                descriptor = current,
            ) is HostExchange.Semantic
        )
    }

    @Test
    fun `verified receipt retains historical owner evidence after hosted owner restart`() {
        val result =
            ChangeApplyResult.Verified(
                text("receipt:original"),
                changes,
                ChangeBindingComparison.Compared(ChangeBindingScope.WORKSPACE_SOURCES),
            )
        val raw =
            CanonicalOperationWireBindings.changeApply
                .encodeOutcome(
                    OperationOutcome.Complete(
                        EvidenceEnvelope(CanonicalOperation.CHANGE_APPLY.id, live("/workspace", historical), result)
                    )
                )
                .encoded()
        assertTrue(
            HostDocuments.response(
                raw = raw,
                root = root,
                operation = operation(HostedMutationOperation.CHANGE_APPLY),
                descriptor = current,
            ) is HostExchange.Semantic
        )
    }

    @Test
    fun `historical allowance never accepts another root unverified effect or recovery`() {
        for ((basis, result) in
            listOf(
                live("/other", historical) to
                    ChangeApplyResult.Verified(
                        text("receipt:1"),
                        changes,
                        ChangeBindingComparison.Compared(ChangeBindingScope.WORKSPACE_SOURCES),
                    ),
                live("/workspace", historical) to
                    ChangeApplyResult.AppliedUnverified(
                        text(identity),
                        changes,
                        ChangeApplyUnverifiedReason.COMPILER_OBSERVATION_REJECTED,
                    ),
                live("/workspace", historical) to
                    ChangeApplyResult.RecoveryRequired(
                        text(identity),
                        changes,
                        ChangeApplyRecoveryReason.WRITE_OUTCOME_UNKNOWN,
                    ),
                EvidenceBasis.Published(readTestGeneration(1).refined()) to
                    ChangeApplyResult.Verified(
                        text("receipt:1"),
                        changes,
                        ChangeBindingComparison.Compared(ChangeBindingScope.WORKSPACE_SOURCES),
                    ),
            )) {
            val raw =
                CanonicalOperationWireBindings.changeApply
                    .encodeOutcome(
                        OperationOutcome.Complete(EvidenceEnvelope(CanonicalOperation.CHANGE_APPLY.id, basis, result))
                    )
                    .encoded()
            assertEquals(
                HostExchange.Rejected(HostFailure.RESPONSE_REJECTED),
                HostDocuments.response(
                    raw = raw,
                    root = root,
                    operation = operation(HostedMutationOperation.CHANGE_APPLY),
                    descriptor = current,
                ),
            )
        }
    }

    @Test
    fun `complete recovery requires evidence from the current owner`() {
        for (state in ChangeRecoveryDocumentState.entries) {
            val recovered =
                CanonicalOperationWireBindings.changeRecover
                    .encodeOutcome(
                        OperationOutcome.Complete(
                            EvidenceEnvelope(
                                CanonicalOperation.CHANGE_RECOVER.id,
                                live("/workspace", historical),
                                ChangeRecoverResult(state),
                            )
                        )
                    )
                    .encoded()
            assertEquals(
                HostExchange.Rejected(HostFailure.RESPONSE_REJECTED),
                HostDocuments.response(
                    raw = recovered,
                    root = root,
                    operation = operation(HostedMutationOperation.CHANGE_RECOVER),
                    descriptor = current,
                ),
            )
        }
    }

    @Test
    fun `unresolved recovery retains historical plan evidence without claiming current source proof`() {
        val result = ChangeRecoverResult(ChangeRecoveryDocumentState.RECOVERY_REQUIRED)
        val raw =
            CanonicalOperationWireBindings.changeRecover
                .encodeOutcome(
                    OperationOutcome.Qualified(
                        EvidenceEnvelope(CanonicalOperation.CHANGE_RECOVER.id, live("/workspace", historical), result),
                        io.github.amichne.kast.protocol.contract.ChangeRecoverQualification.MANUAL_RECOVERY_REQUIRED,
                    )
                )
                .encoded()
        assertTrue(
            HostDocuments.response(
                raw = raw,
                root = root,
                operation = operation(HostedMutationOperation.CHANGE_RECOVER),
                descriptor = current,
            ) is HostExchange.Semantic
        )
    }

    @Test
    fun `unresolved recovery cannot turn foreign or published evidence into historical live proof`() {
        for (basis in listOf(live("/other", historical), EvidenceBasis.Published(readTestGeneration(1).refined()))) {
            val raw =
                CanonicalOperationWireBindings.changeRecover
                    .encodeOutcome(
                        OperationOutcome.Qualified(
                            EvidenceEnvelope(
                                CanonicalOperation.CHANGE_RECOVER.id,
                                basis,
                                ChangeRecoverResult(ChangeRecoveryDocumentState.RECOVERY_REQUIRED),
                            ),
                            io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
                                .MANUAL_RECOVERY_REQUIRED,
                        )
                    )
                    .encoded()
            assertEquals(
                HostExchange.Rejected(HostFailure.RESPONSE_REJECTED),
                HostDocuments.response(
                    raw = raw,
                    root = root,
                    operation = operation(HostedMutationOperation.CHANGE_RECOVER),
                    descriptor = current,
                ),
            )
        }
    }

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V, F> Refinement<V, F>.refined(): V = (this as Refinement.Refined).value

    private fun WireEncoding.encoded() = (this as WireEncoding.Encoded).document.toByteArray()
}
