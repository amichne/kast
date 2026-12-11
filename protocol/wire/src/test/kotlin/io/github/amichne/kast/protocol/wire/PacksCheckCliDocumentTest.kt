package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackVersionDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckQualification
import io.github.amichne.kast.protocol.contract.PacksCheckRejection
import io.github.amichne.kast.protocol.contract.PacksCheckResult
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalPacksCheckCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `kast packs check --json` keeps every pack's and rule's typed outcome; the expected documents are written by hand.
 */
class PacksCheckCliDocumentTest {
    private val digest = "a".repeat(64)

    @Test
    fun `a whole listing encodes every pack and rule with status complete`() {
        val result = PacksCheckResult.of(listOf(steps(ruleBinding = bound)))
        val projected = CanonicalPacksCheckCliDocuments.project(OperationOutcome.Complete(envelope(result)))

        assertDocument(
            "complete",
            (projected as ProjectedOperationOutcome.Complete).document,
        )
    }

    @Test
    fun `a listing with a rejected pack or rule is qualified and keeps each typed failure`() {
        val result =
            PacksCheckResult.of(
                listOf(
                    steps(
                        PacksCheckRuleBindingDocument.Rejected(
                            QueryCallbackEffectPackFailureDocument.RuleUnresolved(reference())
                        )
                    ),
                    PacksCheckPackDocument.Rejected(
                        text("packs/broken.json"),
                        QueryCallbackEffectPackFailureDocument.Malformed(text("packs/broken.json")),
                    ),
                )
            )
        val projected =
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(result), PacksCheckQualification.PACKS_REJECTED)
            )

        assertDocument(
            "qualified",
            (projected as ProjectedOperationOutcome.Qualified).document,
        )
    }

    @Test
    fun `a listing that cannot be read is rejected with its typed cause`() {
        val projected =
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Rejected(
                    PacksCheckRejection(QueryCallbackEffectPackFailureDocument.RuleBindingUnavailable)
                )
            )

        assertDocument(
            "rejected",
            (projected as ProjectedOperationOutcome.Rejected).document,
        )
    }

    private val bound = PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.LIBRARY)

    /** Each expected document is written by hand in `packs-check/NAME.expected.json`. */
    private fun assertDocument(name: String, document: CanonicalJsonDocument) {
        val expected = checkNotNull(javaClass.getResource("/packs-check/$name.expected.json")).readText()
        for (detail in ToolOutputDetail.entries) assertEquals(
            Json.parseToJsonElement(expected),
            Json.parseToJsonElement(document.present(detail).value),
            detail.name,
        )
    }

    private fun envelope(result: PacksCheckResult) =
        EvidenceEnvelope(
            CanonicalOperation.PACKS_CHECK.id,
            EvidenceBasis.Published(EvidenceGeneration.parse(1).refined()),
            result,
        )

    private fun steps(ruleBinding: PacksCheckRuleBindingDocument): PacksCheckPackDocument =
        PacksCheckPackDocument.Admitted(
            text("packs/steps.json"),
            CallbackEffectPackIdDocument.parse("acme-steps").refined(),
            CallbackEffectPackVersionDocument.parse(2).refined(),
            CallbackEffectPackDigest.parse(digest).refined(),
            BoundedProtocolList.create(
                    listOf(
                        PacksCheckRuleDocument(CallbackEffectRuleIdDocument.parse("steps-run").refined(), ruleBinding)
                    )
                )
                .refined(),
        )

    private fun reference() =
        QueryCallbackEffectRuleReferenceDocument(
            CallbackEffectPackIdDocument.parse("acme-steps").refined(),
            CallbackEffectPackVersionDocument.parse(2).refined(),
            CallbackEffectPackDigest.parse(digest).refined(),
            CallbackEffectRuleIdDocument.parse("steps-run").refined(),
        )

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V> Refinement<V, *>.refined(): V = (this as Refinement.Refined).value
}
