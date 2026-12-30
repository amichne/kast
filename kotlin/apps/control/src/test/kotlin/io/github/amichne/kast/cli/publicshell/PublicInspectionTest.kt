package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.MAXIMUM_PROTOCOL_TEXT_LENGTH
import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeCleanupQualification
import io.github.amichne.kast.protocol.contract.ChangeCleanupRejection
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.ChangeCleanupResult
import io.github.amichne.kast.protocol.contract.CleanupDocument
import io.github.amichne.kast.protocol.contract.InspectionFindingDocument
import io.github.amichne.kast.protocol.contract.InspectionGapsDocument
import io.github.amichne.kast.protocol.contract.InspectionProblemDocument
import io.github.amichne.kast.protocol.contract.InspectionProfileProblem
import io.github.amichne.kast.protocol.contract.InspectionReadFailure
import io.github.amichne.kast.protocol.contract.InspectionRunQualification
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import io.github.amichne.kast.protocol.contract.InspectionScopeProblem
import io.github.amichne.kast.protocol.contract.InspectionSelectionDocument
import io.github.amichne.kast.protocol.contract.InspectionSiteDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.SkippedInspectionDocument
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason
import io.github.amichne.kast.protocol.wire.presentation.CanonicalInspectionCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Both commands send one profile text to the Host, and the shell exit follows the reply. */
class PublicInspectionTest {
    private val xml = "<profile version=\"1.0\"><option name=\"myName\" value=\"Team\"/></profile>"
    private val gap = SkippedInspectionDocument(text("GrazieInspection"), SkippedInspectionReason.UNAVAILABLE)
    private val problem =
        InspectionProblemDocument(
            rule = text("RemoveEmptyPrimaryConstructor"),
            name = text("Redundant empty primary constructor"),
            severity = text("WARNING"),
            message = text("Remove empty primary constructor"),
            site = InspectionSiteDocument(file = text("/work/Main.kt"), line = 1, start = offset(10), end = offset(12)),
        )

    @Test
    fun `each command needs one path and one profile`() {
        for (command in listOf(listOf("inspection", "run"), listOf("edit", "cleanup"))) {
            assertTrue(parsePublicCliArguments(command + flags()) is Refinement.Refined, command.toString())
            for (rest in
                listOf(
                    emptyList(),
                    listOf("--path", "src"),
                    listOf("--profile", "p.xml"),
                    listOf("--path", "src", "--profile="),
                    flags() + listOf("--request", "-"),
                    flags() + "extra",
                )) assertTrue(parsePublicCliArguments(command + rest) is Refinement.Rejected, rest.toString())
        }
    }

    /** The caller names the file, and the Host reads only its text. A byte order mark is no part of the XML. */
    @Test
    fun `the text of the profile reaches the Host`(@TempDir directory: Path) {
        val _ = Files.writeString(directory.resolve("p.xml"), "\uFEFF$xml")
        val selection = InspectionSelectionDocument(text("src"), text(xml))
        assertEquals(
            listOf(CommandOperation.Read(DaemonCanonicalRead.InspectionRun(InspectionRunRequest(selection)))),
            run(directory, INSPECT, inspected()).operations,
        )
        assertEquals(
            listOf(CommandOperation.Cleanup(ChangeCleanupRequest(selection))),
            run(directory, CLEAN_UP, cleaned()).operations,
        )
    }

    @Test
    fun `a profile that Kast cannot read starts no session`(@TempDir directory: Path) {
        val profile = directory.resolve("p.xml")
        val absent = refusal(directory, PublicShellExit.IO)
        val _ = Files.write(profile, byteArrayOf(0xC3.toByte(), 0x28))
        val notText = refusal(directory, PublicShellExit.INPUT)
        val _ = Files.writeString(profile, "")
        val empty = refusal(directory, PublicShellExit.INPUT)
        val _ = Files.writeString(profile, "x".repeat(MAXIMUM_PROTOCOL_TEXT_LENGTH + 1))
        val large = refusal(directory, PublicShellExit.INPUT)
        assertTrue("INSPECTION_PROFILE_UNREADABLE" in absent, absent)
        assertTrue("MALFORMED_INSPECTION_PROFILE" in notText, notText)
        assertTrue("MALFORMED_INSPECTION_PROFILE" in empty, empty)
        assertTrue("exceeds the protocol size limit" in large, large)
    }

    /** Findings are an answer. Only something that Kast did not read makes the answer less than that. */
    @Test
    fun `findings exit 0, a gap exits 10 and a wrong selection is an input error`(@TempDir directory: Path) {
        val _ = Files.writeString(directory.resolve("p.xml"), xml)
        val expected =
            listOf(
                Triple(INSPECT, inspected(), PublicShellExit.COMPLETE),
                Triple(INSPECT, inspected(gap), PublicShellExit.SEMANTIC),
                Triple(CLEAN_UP, cleaned(), PublicShellExit.COMPLETE),
                Triple(CLEAN_UP, cleaned(gap), PublicShellExit.SEMANTIC),
            ) +
                runRejections().map { (cause, exit) -> Triple(INSPECT, rejectedRun(cause), exit) } +
                cleanupRejections().map { (cause, exit) -> Triple(CLEAN_UP, rejectedCleanup(cause), exit) }
        for ((command, outcome, exit) in expected) {
            assertEquals(exit, run(directory, command, outcome).exit, outcome.document())
        }
    }

    @Test
    fun `the installed schema admits each reply and no reply without its operation`() {
        val replies =
            (listOf(inspected(), inspected(gap)) + runRejections().map { rejectedRun(it.first) }).map {
                CanonicalOperation.INSPECTION_RUN to it
            } +
                (listOf(cleaned(), cleaned(gap)) + cleanupRejections().map { rejectedCleanup(it.first) }).map {
                    CanonicalOperation.CHANGE_CLEANUP to it
                }
        for ((operation, outcome) in replies) {
            val document = Json.parseToJsonElement(outcome.document()).jsonObject
            assertTrue(ToolResults.validatesOperation(operation, document), "$document")
            val unnamed = Json.encodeToJsonElement(document - "operation").jsonObject
            assertFalse(ToolResults.validatesOperation(operation, unnamed), "$unnamed")
        }
    }

    @Test
    fun `a gap names the next step`() {
        assertTrue("\"next_action\":\"DISABLE_INSPECTION\"" in inspected(gap).document(), inspected(gap).document())
    }

    @Test
    fun `help shows a command that a user can copy`() {
        for ((id, command) in
            listOf(
                PublicCliCommandId.INSPECTION_RUN to "kast inspection run",
                PublicCliCommandId.EDIT_CLEANUP to "kast edit cleanup",
            )) {
            val help = publicCliHelp(id)
            assertTrue("$command --path src/main/kotlin --profile .idea/inspectionProfiles/Team.xml" in help, help)
        }
    }

    private fun flags() = listOf("--path", "src", "--profile", "p.xml")

    private fun runRejections(): List<Pair<InspectionRunRejection, PublicShellExit>> =
        InspectionProfileProblem.entries.map { InspectionRunRejection.Profile(it) to PublicShellExit.INPUT } +
            InspectionScopeProblem.entries.map { InspectionRunRejection.Scope(it) to PublicShellExit.INPUT } +
            InspectionReadFailure.entries.map { InspectionRunRejection.Read(it) to PublicShellExit.SEMANTIC }

    private fun cleanupRejections(): List<Pair<ChangeCleanupRejection, PublicShellExit>> =
        runRejections().map { (cause, exit) -> ChangeCleanupRejection.Inspection(cause) to exit } +
            listOf(
                ChangeCleanupRejection.EarlierEditUnfinished to PublicShellExit.SEMANTIC,
                ChangeCleanupRejection.EditRecordsUnavailable to PublicShellExit.SEMANTIC,
                ChangeCleanupRejection.SourceChanged to PublicShellExit.SEMANTIC,
            )

    private fun inspected(vararg gaps: SkippedInspectionDocument): ProjectedOperationOutcome {
        val evidence = envelope(CanonicalOperation.INSPECTION_RUN, result(*gaps))
        return CanonicalInspectionCliDocuments.projectRun(
            if (gaps.isEmpty()) OperationOutcome.Complete(evidence)
            else OperationOutcome.Qualified(evidence, InspectionRunQualification.INSPECTION_INCOMPLETE)
        )
    }

    private fun cleaned(vararg gaps: SkippedInspectionDocument): ProjectedOperationOutcome {
        val evidence =
            envelope(
                CanonicalOperation.CHANGE_CLEANUP,
                ChangeCleanupResult(list(problem.site.file), list(problem), result(*gaps)),
            )
        return CanonicalInspectionCliDocuments.projectCleanup(
            if (gaps.isEmpty()) OperationOutcome.Complete(evidence)
            else OperationOutcome.Qualified(evidence, ChangeCleanupQualification.INSPECTION_INCOMPLETE)
        )
    }

    private fun rejectedRun(cause: InspectionRunRejection) =
        CanonicalInspectionCliDocuments.projectRun(OperationOutcome.Rejected(cause))

    private fun rejectedCleanup(cause: ChangeCleanupRejection) =
        CanonicalInspectionCliDocuments.projectCleanup(OperationOutcome.Rejected(cause))

    private fun result(vararg gaps: SkippedInspectionDocument) =
        InspectionRunResult(
            profile = text("Team"),
            inspectedFiles = 1,
            inspectionsRun = 2,
            findings = list(InspectionFindingDocument(problem, CleanupDocument.NEEDS_CHOICE)),
            gaps =
                InspectionGapsDocument(
                    inspections = list(*gaps),
                    files = list(),
                    moreFiles = 0,
                    unimportedSourceRoots = list(),
                ),
            inspectionsOutsideFiles = list(text("UnusedLibrary")),
        )

    private class Run(val exit: PublicShellExit, val operations: List<CommandOperation>)

    // Budget: the Host reply is scripted at the session's command seam; no child, IDE, or socket.
    private fun run(directory: Path, command: List<String>, outcome: ProjectedOperationOutcome): Run {
        val operations = mutableListOf<CommandOperation>()
        val output =
            preparePublicCli(
                argv = command + flags() + "--json",
                input = InputStream.nullInputStream(),
                directory = directory,
                session = { _ -> session(directory, operations, outcome) },
                invoke = { _, _ -> error("An inspection calls no public tool") },
            )
        return Run(output.exit, operations)
    }

    private fun refusal(directory: Path, exit: PublicShellExit): String {
        val diagnostics = mutableListOf<String>()
        val output =
            preparePublicCli(
                argv = INSPECT + flags(),
                input = InputStream.nullInputStream(),
                directory = directory,
                session = { _ -> error("An unreadable profile starts no session") },
                diagnostic = { diagnostics += it },
                invoke = { _, _ -> error("An inspection calls no public tool") },
            )
        assertEquals(exit, output.exit)
        return diagnostics.joinToString("\n") + output.text
    }

    private fun session(
        directory: Path,
        operations: MutableList<CommandOperation>,
        outcome: ProjectedOperationOutcome,
    ) =
        KastDirectToolSession(
            tools = emptySet(),
            root = { CanonicalRootDiscovery.Discovered(canonicalRootFixture(directory)) },
            invokePublic = { error("An inspection calls no public tool") },
            beginInvocation = { AutoCloseable {} },
            invokeCommand = { operation ->
                operations += operation
                when (outcome) {
                    is ProjectedOperationOutcome.Complete -> CliExit.Complete(outcome.document)
                    is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(outcome.document)
                    is ProjectedOperationOutcome.Rejected -> CliExit.OperationRejected(outcome.document)
                }
            },
        )

    private fun ProjectedOperationOutcome.document(): String =
        when (this) {
            is ProjectedOperationOutcome.Complete -> document.value
            is ProjectedOperationOutcome.Qualified -> document.value
            is ProjectedOperationOutcome.Rejected -> document.value
        }

    private fun <Result> envelope(operation: CanonicalOperation, result: Result) =
        EvidenceEnvelope(operation.id, EvidenceBasis.Published(readTestGeneration(1).refined()), result)

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun offset(raw: Int) = ProtocolOffset.parse(raw).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }

    private companion object {
        val INSPECT = listOf("inspection", "run")
        val CLEAN_UP = listOf("edit", "cleanup")
    }
}
