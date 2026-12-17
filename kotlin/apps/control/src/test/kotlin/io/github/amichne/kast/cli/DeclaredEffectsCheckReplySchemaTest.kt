package io.github.amichne.kast.cli

import io.github.amichne.kast.cli.mcp.McpStructuredResults
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.nio.file.FileSystems
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * `kast declared-effects check` admits a Host reply only when the installed `declared-effects.check` schema accepts it.
 */
class DeclaredEffectsCheckReplySchemaTest {
    private val live =
        EvidenceBasis.Live(
            ReadRootSyntax(FileSystems.getDefault())
                .decode(
                    "/workspace",
                    UUID.fromString("00000000-0000-0000-0000-000000000001"),
                    7,
                    LiveReadContentView.SAVED_PSI_COMMITTED,
                    1,
                )
                .refined()
        )
    private val published = EvidenceBasis.Published(readTestGeneration(7).refined())

    @Test
    fun `every projected outcome satisfies the installed schema`() {
        for (basis in listOf(live, published)) for (outcome in outcomes(basis)) for (detail in
            ToolOutputDetail.entries) {
            val document = outcome.document(detail)
            assertTrue(
                McpStructuredResults.validatesOperation(CanonicalOperation.DECLARED_EFFECTS_CHECK, document),
                "$document",
            )
        }
    }

    @Test
    fun `the installed check and query schemas both admit the rule limit diagnostic`() {
        val path = text("kast/effects/steps.json")
        val failure = QueryDeclaredEffectSetFailureDocument.TooManyRules(path)
        val result = DeclaredEffectsCheckResult.of(listOf(DeclaredEffectsCheckSetDocument.Rejected(path, failure)))
        val check =
            CanonicalDeclaredEffectsCheckCliDocuments.project(
                OperationOutcome.Qualified(
                    EvidenceEnvelope(CanonicalOperation.DECLARED_EFFECTS_CHECK.id, live, result),
                    DeclaredEffectsCheckQualification.RULES_NOT_APPLIED,
                )
            )
        val query =
            CanonicalQueryCliDocuments.project(
                OperationOutcome.Rejected(QueryRunRejection.DeclaredEffectSetRejected(failure))
            )
        for (detail in ToolOutputDetail.entries) {
            assertTrue(
                McpStructuredResults.validatesOperation(
                    CanonicalOperation.DECLARED_EFFECTS_CHECK,
                    check.document(detail),
                )
            )
            assertTrue(McpStructuredResults.validatesOperation(CanonicalOperation.QUERY_RUN, query.document(detail)))
        }
    }

    /** Each case in the resource changes one field of the valid reply, which the schema must refuse. */
    @Test
    fun `an unknown outcome, set, or binding is not a sets check reply`() {
        val replies =
            Json.parseToJsonElement(
                    checkNotNull(javaClass.getResource("/declared-effects-check/replies.json")).readText()
                )
                .jsonObject
        val valid = replies.getValue("valid").jsonObject
        assertTrue(McpStructuredResults.validatesOperation(CanonicalOperation.DECLARED_EFFECTS_CHECK, valid))
        for (case in replies.getValue("invalid").jsonArray.map { it.jsonObject }) {
            assertFalse(
                McpStructuredResults.validatesOperation(
                    CanonicalOperation.DECLARED_EFFECTS_CHECK,
                    case.getValue("document").jsonObject,
                ),
                case.getValue("defect").toString(),
            )
        }
    }

    private fun admittedSet(): DeclaredEffectsCheckSetDocument =
        DeclaredEffectsCheckSetDocument.Admitted(
            text("kast/effects/steps.json"),
            DeclaredEffectSetIdDocument.parse("acme-steps").refined(),
            DeclaredEffectSetVersionDocument.parse(1).refined(),
            DeclaredEffectSetDigest.parse("b".repeat(64)).refined(),
            BoundedProtocolList.create(
                    listOf(
                        DeclaredEffectsCheckRuleDocument(
                            CallbackEffectRuleIdDocument.parse("steps.step").refined(),
                            DeclaredEffectsCheckRuleBindingDocument.Applies(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
                            ),
                        )
                    )
                )
                .refined(),
        )

    private fun outcomes(basis: EvidenceBasis): List<ProjectedOperationOutcome> {
        val admitted = admittedSet()
        val verdicts = verdictSet()
        val rejected =
            DeclaredEffectsCheckSetDocument.Rejected(
                text("kast/effects/broken.json"),
                QueryDeclaredEffectSetFailureDocument.Malformed(text("kast/effects/broken.json")),
            )
        fun envelope(sets: List<DeclaredEffectsCheckSetDocument>) =
            EvidenceEnvelope(CanonicalOperation.DECLARED_EFFECTS_CHECK.id, basis, DeclaredEffectsCheckResult.of(sets))
        fun partial(sets: List<DeclaredEffectsCheckSetDocument>, qualification: DeclaredEffectsCheckQualification) =
            CanonicalDeclaredEffectsCheckCliDocuments.project(OperationOutcome.Qualified(envelope(sets), qualification))
        return listOf(
            CanonicalDeclaredEffectsCheckCliDocuments.project(OperationOutcome.Complete(envelope(listOf(admitted)))),
            partial(listOf(admitted, rejected), DeclaredEffectsCheckQualification.RULES_NOT_APPLIED),
            partial(listOf(verdicts), DeclaredEffectsCheckQualification.RULES_NOT_APPLIED),
            partial(listOf(admitted), DeclaredEffectsCheckQualification.RULES_COMPILER_PROVEN),
            CanonicalDeclaredEffectsCheckCliDocuments.project(
                OperationOutcome.Rejected(
                    DeclaredEffectsCheckRejection(
                        QueryDeclaredEffectSetFailureDocument.ManifestMissing(text("kast-declared-effects.json"))
                    )
                )
            ),
        )
    }

    private fun ProjectedOperationOutcome.document(detail: ToolOutputDetail): JsonObject =
        Json.parseToJsonElement(
                when (this) {
                        is ProjectedOperationOutcome.Complete -> document
                        is ProjectedOperationOutcome.Qualified -> document
                        is ProjectedOperationOutcome.Rejected -> document
                    }
                    .present(detail)
                    .value
            )
            .jsonObject

    /** One set whose rules carry each verdict a bound rule can have besides `BOUND`. */
    private fun verdictSet(): DeclaredEffectsCheckSetDocument =
        DeclaredEffectsCheckSetDocument.Admitted(
            text("kast/effects/flow.json"),
            DeclaredEffectSetIdDocument.parse("acme-flow").refined(),
            DeclaredEffectSetVersionDocument.parse(1).refined(),
            DeclaredEffectSetDigest.parse("c".repeat(64)).refined(),
            BoundedProtocolList.create(
                    listOf(
                        rule(
                            "flow.once",
                            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                                DeclaredEffectsCheckRuleProofDocument.SCAN,
                            ),
                        ),
                        rule(
                            "flow.eager",
                            DeclaredEffectsCheckRuleBindingDocument.Contradicted(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
                            ),
                        ),
                        rule(
                            "flow.value",
                            DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                                DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.NOT_A_FUNCTION_PARAMETER,
                            ),
                        ),
                    )
                )
                .refined(),
        )

    private fun rule(id: String, binding: DeclaredEffectsCheckRuleBindingDocument) =
        DeclaredEffectsCheckRuleDocument(CallbackEffectRuleIdDocument.parse(id).refined(), binding)

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V> Refinement<V, *>.refined(): V = (this as Refinement.Refined).value
}
