package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `kast declared-effects check --json` keeps every set's and rule's typed outcome; the expected documents are written
 * by hand.
 */
class DeclaredEffectsCheckCliDocumentTest {
    private val digest = "a".repeat(64)

    @Test
    fun `a whole listing encodes every set and rule with status complete`() {
        val result = DeclaredEffectsCheckResult.of(listOf(steps(ruleBinding = bound)))
        val projected = CanonicalDeclaredEffectsCheckCliDocuments.project(OperationOutcome.Complete(envelope(result)))

        assertDocument(
            "complete",
            (projected as ProjectedOperationOutcome.Complete).document,
        )
    }

    @Test
    fun `a listing with a rejected set or rule is qualified and keeps each typed failure`() {
        val result =
            DeclaredEffectsCheckResult.of(
                listOf(
                    steps(
                        DeclaredEffectsCheckRuleBindingDocument.Invalid(
                            QueryDeclaredEffectSetFailureDocument.RuleUnresolved(reference())
                        )
                    ),
                    DeclaredEffectsCheckSetDocument.Rejected(
                        text("effects/broken.json"),
                        QueryDeclaredEffectSetFailureDocument.Malformed(text("effects/broken.json")),
                    ),
                )
            )
        val projected =
            CanonicalDeclaredEffectsCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(result), DeclaredEffectsCheckQualification.RULES_NOT_APPLIED)
            )

        assertDocument(
            "partial",
            (projected as ProjectedOperationOutcome.Qualified).document,
        )
    }

    /** Every rule binds, but the compiler already proves each answer, so the listing has a qualification of its own. */
    @Test
    fun `a listing whose rules the compiler already proves is qualified with its own cause`() {
        val result =
            DeclaredEffectsCheckResult.of(
                listOf(
                    steps(
                        "steps-run" to
                            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                                DeclaredEffectsCheckRuleProofDocument.SCAN,
                            ),
                        "steps-inline" to
                            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                                DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER,
                            ),
                        "steps-binary" to
                            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                                DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                                DeclaredEffectsCheckRuleProofDocument.BINARY_CONTRACT,
                            ),
                    )
                )
            )
        val projected =
            CanonicalDeclaredEffectsCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(result), DeclaredEffectsCheckQualification.RULES_COMPILER_PROVEN)
            )

        assertDocument("compiler-proven", (projected as ProjectedOperationOutcome.Qualified).document)
    }

    @Test
    fun `a contradicted and an unproven rule keep their origin and reason`() {
        val result =
            DeclaredEffectsCheckResult.of(
                listOf(
                    steps(
                        "steps-run" to
                            DeclaredEffectsCheckRuleBindingDocument.Contradicted(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
                            ),
                        "steps-value" to
                            DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                                DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.NOT_A_FUNCTION_PARAMETER,
                            ),
                        "steps-limit" to
                            DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.LIMIT_REACHED,
                            ),
                    )
                )
            )
        val projected =
            CanonicalDeclaredEffectsCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(result), DeclaredEffectsCheckQualification.RULES_NOT_APPLIED)
            )

        assertDocument("unapplied", (projected as ProjectedOperationOutcome.Qualified).document)
    }

    @Test
    fun `a listing that cannot be read is rejected with its typed cause`() {
        val projected =
            CanonicalDeclaredEffectsCheckCliDocuments.project(
                OperationOutcome.Rejected(
                    DeclaredEffectsCheckRejection(QueryDeclaredEffectSetFailureDocument.RuleBindingUnavailable)
                )
            )

        assertDocument(
            "rejected",
            (projected as ProjectedOperationOutcome.Rejected).document,
        )
    }

    private val bound = DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.LIBRARY)

    /** Each expected document is written by hand in `declared-effects-check/NAME.expected.json`. */
    private fun assertDocument(name: String, document: CanonicalJsonDocument) {
        val expected = checkNotNull(javaClass.getResource("/declared-effects-check/$name.expected.json")).readText()
        for (detail in ToolOutputDetail.entries) assertEquals(
            Json.parseToJsonElement(expected),
            Json.parseToJsonElement(document.present(detail).value),
            detail.name,
        )
    }

    private fun envelope(result: DeclaredEffectsCheckResult) =
        EvidenceEnvelope(
            CanonicalOperation.DECLARED_EFFECTS_CHECK.id,
            EvidenceBasis.Published(readTestGeneration(1).refined()),
            result,
        )

    private fun steps(ruleBinding: DeclaredEffectsCheckRuleBindingDocument): DeclaredEffectsCheckSetDocument =
        steps("steps-run" to ruleBinding)

    private fun steps(
        vararg rules: Pair<String, DeclaredEffectsCheckRuleBindingDocument>,
    ): DeclaredEffectsCheckSetDocument =

        DeclaredEffectsCheckSetDocument.Admitted(
            text("effects/steps.json"),
            DeclaredEffectSetIdDocument.parse("acme-steps").refined(),
            DeclaredEffectSetVersionDocument.parse(2).refined(),
            DeclaredEffectSetDigest.parse(digest).refined(),
            BoundedProtocolList.create(
                    rules.map { (id, binding) ->
                        DeclaredEffectsCheckRuleDocument(CallbackEffectRuleIdDocument.parse(id).refined(), binding)
                    }
                )
                .refined(),
        )

    private fun reference() =
        QueryCallbackEffectRuleReferenceDocument(
            DeclaredEffectSetIdDocument.parse("acme-steps").refined(),
            DeclaredEffectSetVersionDocument.parse(2).refined(),
            DeclaredEffectSetDigest.parse(digest).refined(),
            CallbackEffectRuleIdDocument.parse("steps-run").refined(),
        )

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V> Refinement<V, *>.refined(): V = (this as Refinement.Refined).value
}
