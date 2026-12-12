package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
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
import io.github.amichne.kast.protocol.contract.PacksCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleUnprovenDocument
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

    /** Every rule binds, but the compiler already proves each answer, so the listing has a qualification of its own. */
    @Test
    fun `a listing whose rules the compiler already proves is qualified with its own cause`() {
        val result =
            PacksCheckResult.of(
                listOf(
                    steps(
                        "steps-run" to
                            PacksCheckRuleBindingDocument.CompilerProven(
                                PacksCheckRuleOriginDocument.WORKSPACE,
                                PacksCheckRuleProofDocument.SCAN,
                            ),
                        "steps-inline" to
                            PacksCheckRuleBindingDocument.CompilerProven(
                                PacksCheckRuleOriginDocument.WORKSPACE,
                                PacksCheckRuleProofDocument.INLINE_PARAMETER,
                            ),
                        "steps-binary" to
                            PacksCheckRuleBindingDocument.CompilerProven(
                                PacksCheckRuleOriginDocument.LIBRARY,
                                PacksCheckRuleProofDocument.BINARY_CONTRACT,
                            ),
                    )
                )
            )
        val projected =
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(result), PacksCheckQualification.RULES_COMPILER_PROVEN)
            )

        assertDocument("compiler-proven", (projected as ProjectedOperationOutcome.Qualified).document)
    }

    @Test
    fun `a contradicted and an unproven rule keep their origin and reason`() {
        val result =
            PacksCheckResult.of(
                listOf(
                    steps(
                        "steps-run" to
                            PacksCheckRuleBindingDocument.Contradicted(PacksCheckRuleOriginDocument.WORKSPACE),
                        "steps-value" to
                            PacksCheckRuleBindingDocument.Unproven(
                                PacksCheckRuleOriginDocument.LIBRARY,
                                PacksCheckRuleUnprovenDocument.NOT_A_FUNCTION_PARAMETER,
                            ),
                        "steps-limit" to
                            PacksCheckRuleBindingDocument.Unproven(
                                PacksCheckRuleOriginDocument.WORKSPACE,
                                PacksCheckRuleUnprovenDocument.LIMIT_REACHED,
                            ),
                    )
                )
            )
        val projected =
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(result), PacksCheckQualification.PACKS_REJECTED)
            )

        assertDocument("unapplied", (projected as ProjectedOperationOutcome.Qualified).document)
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
            EvidenceBasis.Published(readTestGeneration(1).refined()),
            result,
        )

    private fun steps(ruleBinding: PacksCheckRuleBindingDocument): PacksCheckPackDocument =
        steps("steps-run" to ruleBinding)

    private fun steps(vararg rules: Pair<String, PacksCheckRuleBindingDocument>): PacksCheckPackDocument =
        PacksCheckPackDocument.Admitted(
            text("packs/steps.json"),
            CallbackEffectPackIdDocument.parse("acme-steps").refined(),
            CallbackEffectPackVersionDocument.parse(2).refined(),
            CallbackEffectPackDigest.parse(digest).refined(),
            BoundedProtocolList.create(
                    rules.map { (id, binding) ->
                        PacksCheckRuleDocument(CallbackEffectRuleIdDocument.parse(id).refined(), binding)
                    }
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
