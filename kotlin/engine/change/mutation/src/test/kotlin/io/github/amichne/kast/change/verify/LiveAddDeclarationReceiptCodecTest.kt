package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.apply.LiveChangeEffect
import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.contract.ChangePlanningEvidenceFingerprintDocument
import io.github.amichne.kast.change.contract.ChangePlanningEvidenceProjection
import io.github.amichne.kast.change.contract.DurableAddDeclarationPlanningEvidence
import io.github.amichne.kast.change.contract.DurableAddDeclarationRelationEvidence
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.change.contract.LiveChangeBasis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.IdeReadEpochRevision
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

@OptIn(ReceiptCodec::class)
class LiveAddDeclarationReceiptCodecTest {
    private val fixtureJson = Json {
        encodeDefaults = true
        explicitNulls = true
    }
    private val paths = MutationPathSyntax(java.nio.file.FileSystems.getDefault())

    @Test
    fun `keyless receipt names existing local operation and rejects another host or plan`() {
        val receipt = historicalReceiptFixture(local = true)
        val encoded = LiveAddDeclarationReceiptCodec.encode(receipt)
        val content = Json.parseToJsonElement(encoded).jsonObject.getValue("content").jsonObject
        val body = content.getValue("body").jsonObject
        assertEquals(JsonPrimitive(2), content.getValue("version"))
        assertFalse("approval" in body)
        val execution = body.getValue("execution").jsonObject
        assertEquals(setOf("type", "operation", "root", "host", "planId"), execution.keys)
        assertEquals(JsonPrimitive("LOCAL_ENDPOINT_OPERATION"), execution.getValue("type"))
        assertEquals(JsonPrimitive("CHANGE_APPLY"), execution.getValue("operation"))
        assertEquals(JsonPrimitive("/workspace"), execution.getValue("root"))
        assertEquals(JsonPrimitive("00000000-0000-0000-0000-000000000001"), execution.getValue("host"))
        assertEquals(JsonPrimitive(receipt.plan.planId.value), execution.getValue("planId"))
        assertEquals(
            encoded,
            LiveAddDeclarationReceiptCodec.encode(
                LiveAddDeclarationReceiptCodec.decode(paths, encoded).receiptRefined()
            ),
        )
        for ((field, value) in
            listOf(
                "host" to UUID(0, 99).toString(),
                "planId" to "f".repeat(64),
                "root" to "/other",
                "operation" to "CHANGE_RECOVER",
            )) {
            val document = fixtureJson.decodeFromString<LiveReceiptDocumentV2>(encoded)
            val original = document.content.body.execution
            val changed =
                when (field) {
                    "host" -> original.copy(host = value)
                    "planId" -> original.copy(planId = value)
                    "root" -> original.copy(root = value)
                    "operation" -> original.copy(operation = LiveChangeEffect.CHANGE_RECOVER)
                    else -> error("Unexpected fixture field")
                }
            val altered =
                fixtureJson.encodeToString(
                    document.copy(
                        content = document.content.copy(body = document.content.body.copy(execution = changed))
                    )
                )
            assertEquals(LiveReceiptFailure.APPROVAL_MISMATCH, rejected(altered))
        }
    }

    @Test
    fun `a compared receipt stores the scope of its comparison under codec version three`() {
        val receipt = historicalReceiptFixture(local = true, bindings = comparedBindingsFixture(references = 2))
        val encoded = LiveAddDeclarationReceiptCodec.encode(receipt)
        val content = Json.parseToJsonElement(encoded).jsonObject.getValue("content").jsonObject
        assertEquals(JsonPrimitive(3), content.getValue("version"))
        assertEquals(3, LiveAddDeclarationReceiptCodec.version(receipt))
        val comparison = content.getValue("body").jsonObject.getValue("bindingComparison").jsonObject
        assertEquals(setOf("scope", "introducedDeclarations", "referencesInsideAddedText"), comparison.keys)
        assertEquals(JsonPrimitive("WORKSPACE_SOURCES"), comparison.getValue("scope"))
        assertEquals(JsonPrimitive(1), comparison.getValue("introducedDeclarations"))
        assertEquals(JsonPrimitive(2), comparison.getValue("referencesInsideAddedText"))
        val restored = LiveAddDeclarationReceiptCodec.decode(paths, encoded).receiptRefined()
        assertEquals(receipt.bindings, restored.bindings)
        assertEquals(receipt.identity, restored.identity)
        assertEquals(encoded, LiveAddDeclarationReceiptCodec.encode(restored))
    }

    @Test
    fun `the published version three document keeps its identity and exact bytes`() {
        val encoded = checkNotNull(javaClass.getResource("/live-add-declaration-receipt-v3.json")).readText().trim()
        val restored = LiveAddDeclarationReceiptCodec.decode(paths, encoded).receiptRefined()
        assertEquals(comparedBindingsFixture(references = 2), restored.bindings)
        assertEquals(encoded, LiveAddDeclarationReceiptCodec.encode(restored))
        assertEquals(
            encoded,
            LiveAddDeclarationReceiptCodec.encode(
                historicalReceiptFixture(local = true, bindings = comparedBindingsFixture(references = 2))
            ),
        )
    }

    @Test
    fun `a receipt that predates the comparison restores without one and keeps its bytes and identity`() {
        val uncompared = historicalReceiptFixture(local = true)
        val encoded = LiveAddDeclarationReceiptCodec.encode(uncompared)
        assertEquals(2, LiveAddDeclarationReceiptCodec.version(uncompared))
        val restored = LiveAddDeclarationReceiptCodec.decode(paths, encoded).receiptRefined()
        assertEquals(HistoricalBindingComparison.NotRecorded, restored.bindings)
        assertEquals(encoded, LiveAddDeclarationReceiptCodec.encode(restored))
        val compared = historicalReceiptFixture(local = true, bindings = comparedBindingsFixture())
        assertNotEquals(uncompared.identity, compared.identity)
    }

    @Test
    fun `the stored comparison is bound to the receipt identity and to its codec version`() {
        val encoded =
            LiveAddDeclarationReceiptCodec.encode(
                historicalReceiptFixture(local = true, bindings = comparedBindingsFixture())
            )
        val document = fixtureJson.decodeFromString<LiveReceiptDocumentV3>(encoded)
        val body = document.content.body
        fun altered(comparison: LiveReceiptBindingComparison) =
            fixtureJson.encodeToString(
                document.copy(content = document.content.copy(body = body.copy(bindingComparison = comparison)))
            )
        assertEquals(
            LiveReceiptFailure.IDENTITY_MISMATCH,
            rejected(altered(body.bindingComparison.copy(referencesInsideAddedText = 7))),
        )
        assertEquals(LiveReceiptFailure.MALFORMED, rejected(altered(body.bindingComparison.copy(scope = "ALL_CODE"))))
        assertEquals(
            LiveReceiptFailure.MALFORMED,
            rejected(altered(body.bindingComparison.copy(introducedDeclarations = 0))),
        )
        assertEquals(
            LiveReceiptFailure.MALFORMED,
            rejected(altered(body.bindingComparison.copy(referencesInsideAddedText = -1))),
        )
        // A version 2 document cannot carry the comparison, and a version 3 document cannot omit it.
        assertEquals(
            LiveReceiptFailure.MALFORMED,
            rejected(fixtureJson.encodeToString(document.copy(content = document.content.copy(version = 2)))),
        )
        val uncompared = LiveAddDeclarationReceiptCodec.encode(historicalReceiptFixture(local = true))
        val relabelled = fixtureJson.decodeFromString<LiveReceiptDocumentV2>(uncompared)
        assertEquals(
            LiveReceiptFailure.MALFORMED,
            rejected(fixtureJson.encodeToString(relabelled.copy(content = relabelled.content.copy(version = 3)))),
        )
    }

    @Test
    fun `a controller approved receipt cannot claim a comparison`() {
        assertEquals(
            LiveReceiptFailure.VERSION_UNSUPPORTED,
            assertInstanceOf<Refinement.Rejected<LiveReceiptFailure>>(
                    historicalReceiptRestoration(local = false, bindings = comparedBindingsFixture())
                )
                .failure,
        )
    }

    @Test
    fun `legacy receipt retains its independently stored identity and exact bytes`() {
        val encoded =
            checkNotNull(javaClass.getResource("/live-add-declaration-receipt-v1-plan-v2.json")).readText().trim()
        val restored = LiveAddDeclarationReceiptCodec.decode(paths, encoded).receiptRefined()
        assertEquals(
            "receipt:4af87ed7915b41b064bc84b92a7047bb26f467da6e8a8173029e2f7f8c12b15c",
            restored.identity.spelling(),
        )
        assertEquals(encoded, LiveAddDeclarationReceiptCodec.encode(restored))
    }

    @Test
    fun `historical receipt round trip retains exact plan scope approval recovery and observed evidence`() {
        val receipt = historicalReceiptFixture()
        val encoded = LiveAddDeclarationReceiptCodec.encode(receipt)
        val restored = LiveAddDeclarationReceiptCodec.decode(paths, encoded).receiptRefined()
        assertEquals(encoded, LiveAddDeclarationReceiptCodec.encode(restored))
        assertEquals(receipt.identity, restored.identity)
        assertEquals(receipt.before.reference, restored.before.reference)
        assertEquals(receipt.after.reference, restored.after.reference)
        assertEquals(receipt.after.model.sourceRoots, restored.after.model.sourceRoots)
        assertEquals(receipt.postimage, restored.postimage)
        assertEquals(receipt.anchor, restored.anchor)
        assertEquals(receipt.evidence, restored.evidence)
        assertEquals(
            (receipt.execution as HistoricalLiveApproval).call,
            (restored.execution as HistoricalLiveApproval).call,
        )
        assertEquals(receipt.recovery, restored.recovery)
        assertEquals(receipt.semanticObligations, restored.semanticObligations)
        assertEquals(receipt.liveObligations, restored.liveObligations)
        assertFalse(encoded.contains("generation"))
    }

    @Test
    fun `receipt identity binds postimage approval and observed recovery chain`() {
        val document = original()
        val body = document.content.body
        assertEquals(
            LiveReceiptFailure.IDENTITY_MISMATCH,
            rejected(document.withBody(body.copy(postimage = "4".repeat(64)))),
        )
        assertEquals(
            LiveReceiptFailure.IDENTITY_MISMATCH,
            rejected(document.withBody(body.copy(approval = body.approval.copy(call = "different-call")))),
        )
        assertEquals(
            LiveReceiptFailure.RECOVERY_MISMATCH,
            rejected(document.withBody(body.copy(recovery = body.recovery.copy(applied = body.recovery.prepared)))),
        )
    }

    @Test
    fun `missing obligations or incomplete semantic evidence cannot be restored`() {
        val document = original()
        val body = document.content.body
        assertEquals(
            LiveReceiptFailure.OBLIGATIONS_INCOMPLETE,
            rejected(document.withBody(body.copy(semanticObligations = emptyList()))),
        )
        assertEquals(
            LiveReceiptFailure.OBLIGATIONS_INCOMPLETE,
            rejected(document.withBody(body.copy(liveObligations = emptyList()))),
        )
        val proof = body.evidence
        val incomplete =
            ReceiptEvidenceFixture(
                relations = proof.relations,
                traversals = emptyList(),
                diagnostics = proof.diagnostics,
                fingerprint = proof.fingerprint,
            )
        val changed =
            fixtureJson.decodeFromString<DurableAddDeclarationPlanningEvidence>(fixtureJson.encodeToString(incomplete))
        assertEquals(
            LiveReceiptFailure.VERIFICATION_EVIDENCE_INCOMPLETE,
            rejected(document.withBody(body.copy(evidence = changed))),
        )
    }

    @Test
    fun `stale owner epoch and changed after model are rejected`() {
        val document = original()
        val body = document.content.body
        listOf(
                body.after.copy(owner = UUID(0, 99).toString()),
                body.after.copy(epoch = 6),
                body.after.copy(model = fixtureJson.encodeToJsonElement(emptyList<JsonElement>())),
            )
            .forEach { after ->
                assertEquals(
                    LiveReceiptFailure.RESULTING_BASIS_MISMATCH,
                    rejected(document.withBody(body.copy(after = after))),
                )
            }
    }

    @Test
    fun `unknown version and malformed shape fail closed`() {
        val document = original()
        val unsupported = document.copy(content = document.content.copy(version = 99))
        val unknown = UnrecognizedDocument(document.identity, document.content, true)
        assertEquals(LiveReceiptFailure.VERSION_UNSUPPORTED, rejected(fixtureJson.encodeToString(unsupported)))
        assertEquals(LiveReceiptFailure.MALFORMED, rejected(fixtureJson.encodeToString(document).dropLast(1)))
        assertEquals(LiveReceiptFailure.MALFORMED, rejected(fixtureJson.encodeToString(unknown)))
    }

    /** The contract protects the constructor of its evidence. Change only the stored traversal list. */
    @Serializable
    private data class ReceiptEvidenceFixture(
        val relations: List<DurableAddDeclarationRelationEvidence>,
        val traversals: List<ChangePlanningEvidenceProjection>,
        val diagnostics: List<ChangePlanningEvidenceProjection>,
        val fingerprint: ChangePlanningEvidenceFingerprintDocument,
    )

    @Serializable
    private data class UnrecognizedDocument(val identity: String, val content: LiveReceiptContent, val unknown: Boolean)

    private fun original(): LiveReceiptDocument {
        val encoded = LiveAddDeclarationReceiptCodec.encode(historicalReceiptFixture())
        val original = fixtureJson.decodeFromString<LiveReceiptDocument>(encoded)
        assertEquals(encoded, fixtureJson.encodeToString(original))
        return original
    }

    private fun LiveReceiptDocument.withBody(body: LiveReceiptBody) =
        fixtureJson.encodeToString(copy(content = content.copy(body = body)))

    private fun rejected(encoded: String) =
        assertInstanceOf<Refinement.Rejected<LiveReceiptFailure>>(LiveAddDeclarationReceiptCodec.decode(paths, encoded))
            .failure
}

/**
 * Synthetic historical data for codec/storage checks. It is never admitted as live authority or verified application.
 */
internal fun historicalReceiptFixture(
    local: Boolean = false,
    bindings: HistoricalBindingComparison = HistoricalBindingComparison.NotRecorded,
): HistoricalLiveAddDeclarationReceipt = historicalReceiptRestoration(local, bindings).receiptRefined()

internal fun comparedBindingsFixture(references: Int = 0): HistoricalBindingComparison.Compared =
    HistoricalBindingComparison.Compared.restore(BindingComparisonScope.WORKSPACE_SOURCES, 1, references)
        .receiptRefined()

private fun historicalReceiptRestoration(
    local: Boolean,
    bindings: HistoricalBindingComparison,
): Refinement<HistoricalLiveAddDeclarationReceipt, LiveReceiptFailure> {
    val plan =
        LiveAddDeclarationPlanCodec.decode(
                checkNotNull(
                        LiveAddDeclarationReceiptCodecTest::class.java.getResource("/live-add-declaration-plan-v2.json")
                    )
                    .readText()
            )
            .receiptRefined()
    val before = plan.basis.observation
    val after =
        LiveChangeBasis.observe(
                before.reference.copy(epoch = IdeReadEpochRevision.parse(8).receiptRefined()),
                before.model,
            )
            .receiptRefined()
    val postimage = receiptPostimageDigest()
    return HistoricalLiveAddDeclarationReceipt.restore(
        plan = plan,
        result =
            HistoricalLiveSemanticResult(
                after = after,
                postimage = WorkspaceSourceContentHash.parse(postimage).receiptRefined(),
                anchor = plan.target.evidence,
                observedDelta = plan.expectedSemanticDelta,
                evidence = plan.evidence,
                bindings = bindings,
            ),
        execution = receiptExecutionFixture(plan, local),
        recovery =
            HistoricalLiveRecovery(
                plan.planId,
                HistoricalRecoveryRecordDigest.parse("a".repeat(64)).receiptRefined(),
                HistoricalRecoveryRecordDigest.parse("b".repeat(64)).receiptRefined(),
            ),
        obligations =
            HistoricalLiveReceiptObligations(
                plan.requiredVerification.semanticObligations,
                plan.requiredVerification.liveObligations,
            ),
    )
}

private fun receiptExecutionFixture(
    plan: io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan,
    local: Boolean,
): HistoricalLiveExecution =
    if (local) {
        val before = plan.basis.observation.reference
        HistoricalLiveExecution.LocalEndpointOperation.restore(
                plan = plan,
                planId = plan.planId,
                root = before.workspaceRoot,
                host = before.host,
                operation = io.github.amichne.kast.change.apply.LiveChangeEffect.CHANGE_APPLY,
            )
            .receiptRefined()
    } else receiptApprovalFixture()

private fun receiptApprovalFixture(): HistoricalLiveApproval =
    HistoricalLiveApproval.restore(
            thread = "fixture-thread",
            turn = "fixture-turn",
            call = "fixture-call",
            challenge = HistoricalApprovalChallenge.parse("c".repeat(64)).receiptRefined(),
        )
        .receiptRefined()

private fun receiptPostimageDigest(): String =
    MessageDigest.getInstance("SHA-256")
        .digest("package sample\nfun service() = 1\n\nfun added() = 1\n".toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

private fun <T, F> Refinement<T, F>.receiptRefined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value
