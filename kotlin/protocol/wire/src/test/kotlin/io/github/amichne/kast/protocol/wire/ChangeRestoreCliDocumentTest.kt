package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeRestoreEdit
import io.github.amichne.kast.protocol.contract.ChangeRestoreEndDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreFileFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreOriginalDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreReplacedDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.ChangeRestoreUnknownDocument
import io.github.amichne.kast.protocol.contract.PresentedWorkspaceRoot
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeRestoreCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The expected documents are written by hand in `change-restore/NAME.expected.json`. The workspace has a space. */
class ChangeRestoreCliDocumentTest {
    private val root = PresentedWorkspaceRoot.fromCanonical("/two words")
    private val file = text("/two words/src/Main.kt")
    private val edit = edit('a')

    @Test
    fun `each end of an edit has a message and a file below the workspace`() {
        val documents =
            ends().map { result ->
                val projected = CanonicalChangeRestoreCliDocuments.project(OperationOutcome.Complete(envelope(result)))
                val document = assertInstanceOf(ProjectedOperationOutcome.Complete::class.java, projected).document
                Json.parseToJsonElement(document.relativeTo(root).value).jsonObject
            }
        for (document in documents) {
            assertEquals(JsonPrimitive("change.restore"), document["operation"])
            assertEquals(JsonPrimitive("COMPLETE"), document["status"])
        }
        assertEquals(
            expected("ended").jsonArray.map { it.jsonArray.toList() },
            documents.map { listOf(it.getValue("message"), it.getValue("result")) },
        )
    }

    @Test
    fun `each rejection keeps its cause and gives the commands that can end the edit`() {
        val documents =
            rejections().map { rejection ->
                val projected = CanonicalChangeRestoreCliDocuments.project(OperationOutcome.Rejected(rejection))
                val document = assertInstanceOf(ProjectedOperationOutcome.Rejected::class.java, projected).document
                Json.parseToJsonElement(document.relativeTo(root).value)
            }
        assertEquals(expected("rejections").jsonArray.toList(), documents)
    }

    private fun ends(): List<ChangeRestoreResult> =
        listOf(
            ChangeRestoreResult.NothingUnfinished,
            ChangeRestoreResult.NotWritten(edit),
            ChangeRestoreResult.AlreadyOriginal(edit),
            ChangeRestoreResult.AlreadyRestored(edit),
            ChangeRestoreResult.Restored(edit, ChangeRestoreReplacedDocument.PARTIAL),
            ChangeRestoreResult.Kept(edit),
        )

    private fun rejections(): List<ChangeRestoreRejection> =
        listOf(
            ChangeRestoreRejection.EditNotFound(edit.planIdentity),
            ChangeRestoreRejection.EditNotStarted(edit),
            ChangeRestoreRejection.EditEnded(edit, ChangeRestoreEndDocument.ORIGINAL),
            ChangeRestoreRejection.EditEnded(edit, ChangeRestoreEndDocument.KEPT),
            ChangeRestoreRejection.OtherEditUnfinished(text("/two words"), edit),
            ChangeRestoreRejection.SeveralUnfinished(
                workspace = text("/two words"),
                edits = BoundedProtocolList.create(listOf(edit, edit('b'))).refined(),
                total = 2,
            ),
            ChangeRestoreRejection.FileNotInEdit(edit, text("/two words/src/Other.kt")),
            ChangeRestoreRejection.DecisionRequired(
                workspace = text("/two words"),
                edit = edit,
                found = ChangeRestoreUnknownDocument.OTHER,
                original = ChangeRestoreOriginalDocument.Text("fun main() = Unit\n"),
            ),
            ChangeRestoreRejection.DecisionRequired(
                workspace = text("/two words"),
                edit = edit,
                found = ChangeRestoreUnknownDocument.MISSING,
                original = ChangeRestoreOriginalDocument.TooLarge(bytes = 70_000),
            ),
            ChangeRestoreRejection.FileUnavailable(edit, ChangeRestoreFileFailure.READ_ONLY),
            ChangeRestoreRejection.WriteUnconfirmed(edit),
            ChangeRestoreRejection.RecordUnavailable(ChangeRestoreRecordFailure.RESTORE_IN_PROGRESS),
            ChangeRestoreRejection.WorkspaceUnavailable,
        )

    private fun envelope(result: ChangeRestoreResult) =
        EvidenceEnvelope(
            CanonicalOperation.CHANGE_RESTORE.id,
            EvidenceBasis.Published(readTestGeneration(1).refined()),
            result,
        )

    private fun edit(digit: Char) = ChangeRestoreEdit(text("plan:${digit.toString().repeat(64)}"), file)

    private fun expected(name: String): JsonElement =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/change-restore/$name.expected.json")).readText())

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}
