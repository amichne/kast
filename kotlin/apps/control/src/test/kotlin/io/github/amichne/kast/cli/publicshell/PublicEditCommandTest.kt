package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.DaemonChangeAction
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.direct.ControlledEdit
import io.github.amichne.kast.cli.direct.ControlledEditPhase
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.direct.phase
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRecoveryDocumentState
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalChangeCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The two controlled edits run as public commands through the same session, phases and change receipt. */
class PublicEditCommandTest {
    @Test
    fun `each edit command admits only a request document and its own tool`() {
        val expected =
            mapOf(
                "add-declaration" to PublicToolIdentity.ADD_DECLARATION,
                "replace-body" to PublicToolIdentity.REPLACE_BODY,
            )
        for ((word, identity) in expected) {
            val stdin = parsePublicCliArguments(listOf("edit", word, "--request", "-", "--json"))
            assertTrue(stdin is Refinement.Refined, stdin.toString())
            val command = (stdin as Refinement.Refined).value as PublicCliCommand.Query
            assertEquals(identity, command.identity)
            assertEquals(PublicCliInput.Stdin, command.input)
            val file = parsePublicCliArguments(listOf("edit", word, "--request", "edit.json"))
            assertEquals(
                PublicCliInput.File("edit.json"),
                ((file as Refinement.Refined).value as PublicCliCommand.Query).input,
            )
            for (rejected in
                listOf(
                    listOf("edit", word),
                    listOf("edit", word, "--ref", "exact:v5:A"),
                    listOf("edit", word, "--request", "-", "--name", "A"),
                    listOf("edit", word, "extra", "--request", "-"),
                )) assertTrue(parsePublicCliArguments(rejected) is Refinement.Rejected, rejected.toString())
        }
    }

    @Test
    fun `add declaration prints the verified change receipt`(@TempDir temporary: Path) {
        val phases = mutableListOf<ControlledEditPhase>()
        val output =
            invoke(temporary, listOf("edit", "add-declaration", "--request", "-", "--json"), ADD) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> {
                        val intent = change.request.intent as ChangeIntentDocument.AddDeclaration
                        assertEquals("fun added() = Unit", intent.declaration.value)
                        complete(TestPlan())
                    }
                    is DaemonChangeAction.Apply -> complete(TestApplication())
                    is DaemonChangeAction.Recover -> error("a verified apply never recovers")
                }
            }
        assertEquals(PublicShellExit.COMPLETE, output.exit)
        assertEquals(listOf(ControlledEditPhase.PLAN, ControlledEditPhase.APPLY), phases)
        val reply = Json.parseToJsonElement(output.text).jsonObject
        assertEquals("COMPLETE", reply.getValue("type").jsonPrimitive.content)
        val document = reply.getValue("document").jsonObject
        assertEquals("COMPLETE", document.getValue("status").jsonPrimitive.content)
        assertEquals(
            "receipt:verified",
            document.getValue("application").jsonObject.getValue("receipt_identity").jsonPrimitive.content,
        )
    }

    @Test
    fun `replace body reads its request from a file and keeps the same receipt`(@TempDir temporary: Path) {
        Files.writeString(temporary.resolve("edit.json"), REPLACE)
        val output =
            invoke(temporary, listOf("edit", "replace-body", "--request", "edit.json"), "") { change ->
                when (change) {
                    is DaemonChangeAction.Plan -> {
                        val intent = change.request.intent as ChangeIntentDocument.ReplaceBody
                        assertEquals("{ return Unit }", intent.body.value)
                        complete(TestPlan())
                    }
                    is DaemonChangeAction.Apply -> complete(TestApplication())
                    is DaemonChangeAction.Recover -> error("a verified apply never recovers")
                }
            }
        assertEquals(PublicShellExit.COMPLETE, output.exit)
        val document = Json.parseToJsonElement(output.text).jsonObject.getValue("document").jsonObject
        assertEquals("COMPLETE", document.getValue("status").jsonPrimitive.content)
    }

    @Test
    fun `a lost apply answer recovers and never claims a verified edit`(@TempDir temporary: Path) {
        val phases = mutableListOf<ControlledEditPhase>()
        val output =
            invoke(temporary, listOf("edit", "add-declaration", "--request", "-"), ADD) { change ->
                phases += change.phase()
                when (change) {
                    is DaemonChangeAction.Plan -> complete(TestPlan())
                    is DaemonChangeAction.Apply -> error("transport lost after an attempted write")
                    is DaemonChangeAction.Recover -> rolledBack()
                }
            }
        assertNotEquals(PublicShellExit.COMPLETE, output.exit)
        assertEquals(listOf(ControlledEditPhase.PLAN, ControlledEditPhase.APPLY, ControlledEditPhase.RECOVER), phases)
        val error = errorOf(output)
        assertEquals("APPLY_UNVERIFIED", error.getValue("code").jsonPrimitive.content)
        assertEquals("ROLLED_BACK", error.getValue("recovery").jsonObject.getValue("state").jsonPrimitive.content)
    }

    @Test
    fun `a planning rejection never reaches the write`(@TempDir temporary: Path) {
        val phases = mutableListOf<ControlledEditPhase>()
        val output =
            invoke(temporary, listOf("edit", "add-declaration", "--request", "-"), ADD) { change ->
                phases += change.phase()
                CliExit.OperationRejected(document(TestPlanningRejection()))
            }
        assertNotEquals(PublicShellExit.COMPLETE, output.exit)
        assertEquals(listOf(ControlledEditPhase.PLAN), phases)
        assertEquals("PLANNING_REJECTED", errorOf(output).getValue("code").jsonPrimitive.content)
    }

    @Test
    fun `an invalid request rejects before any phase`(@TempDir temporary: Path) {
        val output =
            invoke(temporary, listOf("edit", "replace-body", "--request", "-"), ADD) {
                error("an inadmissible request never runs")
            }
        assertNotEquals(PublicShellExit.COMPLETE, output.exit)
    }

    @Test
    fun `describe lists both edits as write commands with their tool contracts`() {
        val inventory =
            Json.parseToJsonElement(
                    encodePublicCliDescriptor(
                        describePublicCli(
                            PublicCliCommand.Describe(
                                PublicToolCatalog.COMPLETE,
                                null,
                                PublicCliDescribeSection.INVENTORY,
                            )
                        )
                    )
                )
                .jsonObject
                .getValue("content")
                .jsonArray
                .map { it.jsonObject }
                .associateBy { it.getValue("command").jsonPrimitive.content }
        for (id in listOf("edit.add-declaration", "edit.replace-body")) {
            val descriptor = inventory.getValue(id)
            assertEquals("WRITE", descriptor.getValue("effect").jsonPrimitive.content)
            assertEquals(
                listOf("FILE", "STDIN"),
                descriptor.getValue("input_modes").jsonArray.map { it.jsonPrimitive.content },
            )
        }
        assertTrue(publicCliHelp(null).lines().any { it.trim() == "kast edit add-declaration" })
        assertTrue("change receipt" in publicCliHelp(PublicCliCommandId.EDIT_REPLACE_BODY))
    }

    private fun invoke(
        temporary: Path,
        argv: List<String>,
        stdin: String,
        operation: (DaemonChangeAction) -> CliExit,
    ): PublicPreparedOutput {
        val root = temporary.toRealPath()
        val changes = ControlledEdit(operation)
        val session =
            KastDirectToolSession(
                tools = setOf(PublicToolIdentity.ADD_DECLARATION, PublicToolIdentity.REPLACE_BODY),
                root = { CanonicalRootDiscovery.Discovered(canonicalRootFixture(root)) },
                invokePublic = changes::invoke,
                beginInvocation = { AutoCloseable {} },
            )
        return preparePublicCli(
            argv,
            ByteArrayInputStream(stdin.toByteArray()),
            root,
            session = { _, _ -> session },
        )
    }

    private fun errorOf(output: PublicPreparedOutput): JsonObject =
        Json.parseToJsonElement(output.text).jsonObject.getValue("document").jsonObject.getValue("error").jsonObject

    private fun rolledBack(): CliExit {
        val evidence =
            EvidenceEnvelope(
                CanonicalOperation.CHANGE_RECOVER.id,
                (readTestGeneration(1) as Refinement.Refined).value,
                ChangeRecoverResult(ChangeRecoveryDocumentState.ROLLED_BACK),
            )
        return when (val outcome = CanonicalChangeCliDocuments.projectRecovery(OperationOutcome.Complete(evidence))) {
            is ProjectedOperationOutcome.Complete -> CliExit.Complete(outcome.document)
            is ProjectedOperationOutcome.Qualified,
            is ProjectedOperationOutcome.Rejected -> error("a rolled-back recovery projects as complete")
        }
    }

    private inline fun <reified T> document(value: T) = CanonicalJsonDocument.generated(serializer<T>()).create(value)

    private inline fun <reified T> complete(value: T) = CliExit.Complete(document(value))

    private companion object {
        val requestJson = Json { encodeDefaults = true }
        val ADD = requestJson.encodeToString(AddDeclarationRequest.serializer(), AddDeclarationRequest())
        val REPLACE = requestJson.encodeToString(ReplaceBodyRequest.serializer(), ReplaceBodyRequest())
    }
}

/** The `add_declaration` request: an issued exact target and the declaration text. */
@Serializable
private data class AddDeclarationRequest(
    @SerialName("exact_target") val exactTarget: String = "exact:v5:AAAAAAAAAAAAAAAAAAAAAQ",
    val declaration: String = "fun added() = Unit",
)

/** The `replace_body` request: an issued exact target and one block body. */
@Serializable
private data class ReplaceBodyRequest(
    @SerialName("exact_target") val exactTarget: String = "exact:v5:AAAAAAAAAAAAAAAAAAAAAQ",
    val body: String = "{ return Unit }",
)

@Serializable
private data class TestPlan(
    val status: String = "COMPLETE",
    @SerialName("plan_identity") val planIdentity: String = "plan:${"a".repeat(64)}",
)

@Serializable
private data class TestApplication(
    val status: String = "COMPLETE",
    val state: String = "VERIFIED",
    @SerialName("receipt_identity") val receiptIdentity: String = "receipt:verified",
)

@Serializable private data class TestPlanningRejection(val status: String = "REJECTED", val reason: String = "stale")
