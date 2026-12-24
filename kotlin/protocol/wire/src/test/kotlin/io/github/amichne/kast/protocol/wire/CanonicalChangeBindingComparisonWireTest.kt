package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeBindingComparison
import io.github.amichne.kast.protocol.contract.ChangeBindingScope
import io.github.amichne.kast.protocol.contract.ChangeFilePreview
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewKind
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewSet
import io.github.amichne.kast.protocol.contract.ChangePreviewDiff
import io.github.amichne.kast.protocol.contract.ChangePreviewPath
import io.github.amichne.kast.protocol.contract.ProtocolText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Host states the comparison of a verified added declaration to Control, and Control never infers one. */
class CanonicalChangeBindingComparisonWireTest {
    @Test
    fun `a verified effect carries its binding comparison and a reply without one is rejected`() {
        val binding = CanonicalOperationWireBindings.changeApply
        for (bindings in
            listOf(
                ChangeBindingComparison.NotRecorded,
                ChangeBindingComparison.Compared(ChangeBindingScope.WORKSPACE_SOURCES),
            )) {
            val result = ChangeApplyResult.Verified(text("receipt:1"), preview(), bindings)
            val document =
                binding
                    .encodeOutcome(
                        OperationOutcome.Complete(
                            EvidenceEnvelope(binding.operation.id, readTestGeneration(17).refinedValue(), result)
                        )
                    )
                    .encodedDocument()
            val decoded = binding.decodeOutcome(document) as WireDecoding.Decoded
            assertEquals(result, (decoded.value as OperationOutcome.Complete).evidence.payload)
        }
        val compared =
            binding
                .encodeOutcome(
                    OperationOutcome.Complete(
                        EvidenceEnvelope(
                            binding.operation.id,
                            readTestGeneration(17).refinedValue(),
                            ChangeApplyResult.Verified(
                                text("receipt:1"),
                                preview(),
                                ChangeBindingComparison.Compared(ChangeBindingScope.WORKSPACE_SOURCES),
                            ),
                        )
                    )
                )
                .encodedDocument()
        val fragment = ""","binding_comparison":{"state":"COMPARED","scope":"WORKSPACE_SOURCES"}"""
        assertTrue(fragment in compared)
        assertTrue(binding.decodeOutcome(compared.replace(fragment, "")) is WireDecoding.Rejected)
        assertTrue(binding.decodeOutcome(compared.replace("WORKSPACE_SOURCES", "ALL_CODE")) is WireDecoding.Rejected)
    }

    private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).refinedValue()

    private fun preview(): ChangeFilePreviewSet =
        ChangeFilePreviewSet.admit(
                listOf(
                    ChangeFilePreview(
                        ChangePreviewPath.parse("src/Target.kt").refinedValue(),
                        ChangeFilePreviewKind.UPDATE,
                        ChangePreviewDiff.parse("-old\n+new").refinedValue(),
                    )
                )
            )
            .refinedValue()

    private fun <Strong, Failure> Refinement<Strong, Failure>.refinedValue(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }

    private fun WireEncoding.encodedDocument(): String =
        when (this) {
            is WireEncoding.Encoded -> document
            is WireEncoding.Rejected -> error("Expected encoding, got $failure")
        }
}
