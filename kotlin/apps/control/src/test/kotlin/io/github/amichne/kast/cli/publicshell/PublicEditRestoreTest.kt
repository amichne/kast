package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreEdit
import io.github.amichne.kast.protocol.contract.ChangeRestoreEndDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreFileFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreOriginalDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreQualification
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreReplacedDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.ChangeRestoreTargetDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreUnknownDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeRestoreCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

private typealias RestoreOutcome =
    OperationOutcome<ChangeRestoreResult, ChangeRestoreQualification, ChangeRestoreRejection>

/** `kast edit restore` sends one decision to the Host, and the shell exit follows the reply. */
class PublicEditRestoreTest {
    private val identity = "plan:${"a".repeat(64)}"
    private val edit = ChangeRestoreEdit(text(identity), text("/work/Main.kt"))
    private val restored =
        OperationOutcome.Complete(envelope(ChangeRestoreResult.Restored(edit, ChangeRestoreReplacedDocument.EDITED)))

    @Test
    fun `the flags name one edit and at most one decision`() {
        assertEquals(command(), parse())
        assertEquals(
            command(edit = ChangeRestoreTargetDocument.Edit(text(identity))),
            parse("--edit", identity),
        )
        assertEquals(command(changed = PublicRestoreDecision.Keep("A.kt")), parse("--keep", "A.kt"))
        assertEquals(command(changed = PublicRestoreDecision.Overwrite("A.kt")), parse("--overwrite=A.kt"))
        assertEquals(
            Refinement.Rejected(
                PublicCliArgumentFailure.Conflict(PublicCliFlag.OVERWRITE, PublicCliCombination.ONE_RESTORE_DECISION)
            ),
            parse("--overwrite", "A.kt", "--keep", "A.kt"),
        )
        for (rest in
            listOf(
                listOf("--edit", "a"),
                listOf("--edit"),
                listOf("--keep="),
                listOf("--overwrite="),
                listOf("--request", "-"),
                listOf("extra"),
            )) assertTrue(parse(*rest.toTypedArray()) is Refinement.Rejected, rest.toString())
    }

    /** The edit names its file below the real workspace, so a file typed in a linked directory must reach that name. */
    @Test
    fun `a decision reaches the Host with the real path of its file`(@TempDir temporary: Path) {
        val real = Files.createDirectories(temporary.toRealPath().resolve("real/src"))
        val linked = Files.createSymbolicLink(temporary.toRealPath().resolve("linked"), real.parent)
        val expected = text(real.resolve("Absent.kt").toString())

        assertEquals(
            listOf(request(ChangeRestoreDecisionDocument.Keep(expected))),
            run(linked, "--keep", "src/Absent.kt").requests,
        )
        assertEquals(
            listOf(request(ChangeRestoreDecisionDocument.Overwrite(expected))),
            run(real, "--overwrite", linked.resolve("src/../src/Absent.kt").toString()).requests,
        )
        assertEquals(listOf(request(ChangeRestoreDecisionDocument.Ask)), run(real).requests)
    }

    @Test
    fun `an edit that ended exits 0 and an unanswered question exits 10`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val done = run(directory)
        assertEquals(PublicShellExit.COMPLETE, done.exit)
        assertEquals(JsonPrimitive("COMPLETE"), done.reply["type"])

        for ((rejection, exit) in rejections()) {
            val run = run(directory, outcome = OperationOutcome.Rejected(rejection))
            assertEquals(exit, run.exit, rejection.toString())
            assertEquals(JsonPrimitive("REJECTED_DOCUMENT"), run.reply["type"])
        }
    }

    @Test
    fun `the installed schema admits each reply and no reply without its message`() {
        val outcomes = listOf(restored) + rejections().map { (rejection, _) -> OperationOutcome.Rejected(rejection) }
        for (outcome in outcomes) {
            val document = Json.parseToJsonElement(document(outcome)).jsonObject
            assertTrue(ToolResults.validatesOperation(CanonicalOperation.CHANGE_RESTORE, document), "$document")
            val silent = Json.encodeToJsonElement(document - "message").jsonObject
            assertFalse(ToolResults.validatesOperation(CanonicalOperation.CHANGE_RESTORE, silent), "$silent")
        }
    }

    @Test
    fun `help shows the command that a user can copy`() {
        val help = publicCliHelp(PublicCliCommandId.EDIT_RESTORE)
        assertTrue("kast edit restore [--workspace DIR]" in help, help)
        assertTrue("[--edit PLAN_IDENTITY] [--keep FILE] [--overwrite FILE]" in help, help)
        assertTrue("Example: kast edit restore --json" in help, help)
        assertTrue(EDIT_RESTORE_LINE in publicCliHelp(PublicCliNamespace.EDIT.commands))
    }

    private fun rejections(): List<Pair<ChangeRestoreRejection, PublicShellExit>> =
        listOf(
            ChangeRestoreRejection.EditNotFound(text(identity)) to PublicShellExit.INPUT,
            ChangeRestoreRejection.EditNotStarted(edit) to PublicShellExit.INPUT,
            ChangeRestoreRejection.EditEnded(edit, ChangeRestoreEndDocument.KEPT) to PublicShellExit.INPUT,
            ChangeRestoreRejection.FileNotInEdit(edit, text("/work/Other.kt")) to PublicShellExit.INPUT,
            ChangeRestoreRejection.OtherEditUnfinished(text("/work"), edit) to PublicShellExit.SEMANTIC,
            ChangeRestoreRejection.DecisionRequired(
                workspace = text("/work"),
                edit = edit,
                found = ChangeRestoreUnknownDocument.OTHER,
                original = ChangeRestoreOriginalDocument.Text(""),
            ) to PublicShellExit.SEMANTIC,
            ChangeRestoreRejection.FileUnavailable(edit, ChangeRestoreFileFailure.UNSAVED) to PublicShellExit.SEMANTIC,
            ChangeRestoreRejection.WriteUnconfirmed(edit) to PublicShellExit.SEMANTIC,
            ChangeRestoreRejection.RecordUnavailable(ChangeRestoreRecordFailure.RECORD_CHANGED) to
                PublicShellExit.SEMANTIC,
            ChangeRestoreRejection.WorkspaceUnavailable to PublicShellExit.SEMANTIC,
        )

    private fun parse(vararg rest: String) = parsePublicCliArguments(listOf("edit", "restore") + rest)

    private fun command(
        edit: ChangeRestoreTargetDocument = ChangeRestoreTargetDocument.Unfinished,
        changed: PublicRestoreDecision = PublicRestoreDecision.Ask,
    ) = Refinement.Refined(PublicCliCommand.RestoreEdit(PublicCliWorkspace.Current, edit, changed))

    private fun request(changed: ChangeRestoreDecisionDocument) =
        ChangeRestoreRequest(ChangeRestoreTargetDocument.Unfinished, changed)

    private class Run(
        val exit: PublicShellExit,
        val reply: JsonObject,
        val requests: List<ChangeRestoreRequest>,
    )

    // Budget: the Host reply is scripted at the session's command seam; no child, IDE, or socket.
    private fun run(directory: Path, vararg rest: String, outcome: RestoreOutcome = restored): Run {
        val requests = mutableListOf<ChangeRestoreRequest>()
        val output =
            preparePublicCli(
                argv = listOf("edit", "restore", "--json") + rest,
                input = InputStream.nullInputStream(),
                directory = directory,
                session = { _ -> session(directory, requests, outcome) },
                invoke = { _, _ -> error("A restore calls no public tool") },
            )
        return Run(output.exit, Json.parseToJsonElement(output.text).jsonObject, requests)
    }

    private fun session(directory: Path, requests: MutableList<ChangeRestoreRequest>, outcome: RestoreOutcome) =
        KastDirectToolSession(
            tools = emptySet(),
            root = { CanonicalRootDiscovery.Discovered(canonicalRootFixture(directory)) },
            invokePublic = { error("A restore calls no public tool") },
            beginInvocation = { AutoCloseable {} },
            invokeCommand = { operation ->
                requests += (operation as CommandOperation.Restore).request
                when (val projected = CanonicalChangeRestoreCliDocuments.project(outcome)) {
                    is ProjectedOperationOutcome.Complete -> CliExit.Complete(projected.document)
                    is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(projected.document)
                    is ProjectedOperationOutcome.Rejected -> CliExit.OperationRejected(projected.document)
                }
            },
        )

    private fun document(outcome: RestoreOutcome): String =
        when (val projected = CanonicalChangeRestoreCliDocuments.project(outcome)) {
            is ProjectedOperationOutcome.Complete -> projected.document.value
            is ProjectedOperationOutcome.Qualified -> projected.document.value
            is ProjectedOperationOutcome.Rejected -> projected.document.value
        }

    private fun envelope(result: ChangeRestoreResult) =
        EvidenceEnvelope(
            CanonicalOperation.CHANGE_RESTORE.id,
            EvidenceBasis.Published(readTestGeneration(1).refined()),
            result,
        )

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }

    private companion object {
        const val EDIT_RESTORE_LINE = "Without --edit, Kast takes the one unfinished edit of the workspace."
    }
}
