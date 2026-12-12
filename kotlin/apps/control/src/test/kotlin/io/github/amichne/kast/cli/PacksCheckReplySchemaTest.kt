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
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalPacksCheckCliDocuments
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

/** `kast packs check` admits a Host reply only when the installed `packs.check` schema accepts it. */
class PacksCheckReplySchemaTest {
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
            assertTrue(McpStructuredResults.validatesOperation(CanonicalOperation.PACKS_CHECK, document), "$document")
        }
    }

    @Test
    fun `the installed check and query schemas both admit the rule limit diagnostic`() {
        val path = text("kast/packs/steps.json")
        val failure = QueryCallbackEffectPackFailureDocument.TooManyRules(path)
        val result = PacksCheckResult.of(listOf(PacksCheckPackDocument.Rejected(path, failure)))
        val check =
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(
                    EvidenceEnvelope(CanonicalOperation.PACKS_CHECK.id, live, result),
                    PacksCheckQualification.PACKS_REJECTED,
                )
            )
        val query =
            CanonicalQueryCliDocuments.project(
                OperationOutcome.Rejected(QueryRunRejection.CallbackEffectPackRejected(failure))
            )
        for (detail in ToolOutputDetail.entries) {
            assertTrue(McpStructuredResults.validatesOperation(CanonicalOperation.PACKS_CHECK, check.document(detail)))
            assertTrue(McpStructuredResults.validatesOperation(CanonicalOperation.QUERY_RUN, query.document(detail)))
        }
    }

    /** Each case in the resource changes one field of the valid reply, which the schema must refuse. */
    @Test
    fun `an unknown outcome, pack, or binding is not a packs check reply`() {
        val replies =
            Json.parseToJsonElement(checkNotNull(javaClass.getResource("/packs-check/replies.json")).readText())
                .jsonObject
        val valid = replies.getValue("valid").jsonObject
        assertTrue(McpStructuredResults.validatesOperation(CanonicalOperation.PACKS_CHECK, valid))
        for (case in replies.getValue("invalid").jsonArray.map { it.jsonObject }) {
            assertFalse(
                McpStructuredResults.validatesOperation(
                    CanonicalOperation.PACKS_CHECK,
                    case.getValue("document").jsonObject,
                ),
                case.getValue("defect").toString(),
            )
        }
    }

    private fun outcomes(basis: EvidenceBasis): List<ProjectedOperationOutcome> {
        val admitted =
            PacksCheckPackDocument.Admitted(
                text("kast/packs/steps.json"),
                CallbackEffectPackIdDocument.parse("acme-steps").refined(),
                CallbackEffectPackVersionDocument.parse(1).refined(),
                CallbackEffectPackDigest.parse("b".repeat(64)).refined(),
                BoundedProtocolList.create(
                        listOf(
                            PacksCheckRuleDocument(
                                CallbackEffectRuleIdDocument.parse("steps.step").refined(),
                                PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.WORKSPACE),
                            )
                        )
                    )
                    .refined(),
            )
        val verdicts = verdictPack()
        val rejected =
            PacksCheckPackDocument.Rejected(
                text("kast/packs/broken.json"),
                QueryCallbackEffectPackFailureDocument.Malformed(text("kast/packs/broken.json")),
            )
        fun envelope(packs: List<PacksCheckPackDocument>) =
            EvidenceEnvelope(CanonicalOperation.PACKS_CHECK.id, basis, PacksCheckResult.of(packs))
        return listOf(
            CanonicalPacksCheckCliDocuments.project(OperationOutcome.Complete(envelope(listOf(admitted)))),
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(listOf(admitted, rejected)), PacksCheckQualification.PACKS_REJECTED)
            ),
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(listOf(verdicts)), PacksCheckQualification.PACKS_REJECTED)
            ),
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Qualified(envelope(listOf(admitted)), PacksCheckQualification.RULES_COMPILER_PROVEN)
            ),
            CanonicalPacksCheckCliDocuments.project(
                OperationOutcome.Rejected(
                    PacksCheckRejection(QueryCallbackEffectPackFailureDocument.ManifestMissing(text("kast-packs.json")))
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

    /** One pack whose rules carry each verdict a bound rule can have besides `BOUND`. */
    private fun verdictPack(): PacksCheckPackDocument =
        PacksCheckPackDocument.Admitted(
            text("kast/packs/flow.json"),
            CallbackEffectPackIdDocument.parse("acme-flow").refined(),
            CallbackEffectPackVersionDocument.parse(1).refined(),
            CallbackEffectPackDigest.parse("c".repeat(64)).refined(),
            BoundedProtocolList.create(
                    listOf(
                        rule(
                            "flow.once",
                            PacksCheckRuleBindingDocument.CompilerProven(
                                PacksCheckRuleOriginDocument.WORKSPACE,
                                PacksCheckRuleProofDocument.SCAN,
                            ),
                        ),
                        rule(
                            "flow.eager",
                            PacksCheckRuleBindingDocument.Contradicted(PacksCheckRuleOriginDocument.WORKSPACE),
                        ),
                        rule(
                            "flow.value",
                            PacksCheckRuleBindingDocument.Unproven(
                                PacksCheckRuleOriginDocument.LIBRARY,
                                PacksCheckRuleUnprovenDocument.NOT_A_FUNCTION_PARAMETER,
                            ),
                        ),
                    )
                )
                .refined(),
        )

    private fun rule(id: String, binding: PacksCheckRuleBindingDocument) =
        PacksCheckRuleDocument(CallbackEffectRuleIdDocument.parse(id).refined(), binding)

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V> Refinement<V, *>.refined(): V = (this as Refinement.Refined).value
}
