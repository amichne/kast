package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallArgumentConditionDocument
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementDetailDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanQualification
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementReadFailureDocument
import io.github.amichne.kast.protocol.contract.CallReplacementReasonDocument
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeProblemDocument
import io.github.amichne.kast.protocol.contract.CallReplacementResidueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementSiteDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ConstructorArgumentDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.contract.UnsupportedDeclarationShapeDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalCallReplacementPlanCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.ByteArrayInputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** `kast edit plan-call-replacement` sends one recipe to the Host, and the shell exit follows the reply. */
class PublicCallReplacementPlanTest {
    private val old = key("v1:function:legacy.legacyFetch:(kotlin.String,kotlin.String?)")
    private val completePlan = OperationOutcome.Complete(envelope(plan(), published()))

    /** The dry run reads its whole meaning from one recipe, so no flag of a query or an edit changes it. */
    @Test
    fun `edit plan-call-replacement takes a recipe and a workspace`() {
        val base = listOf("edit", "plan-call-replacement")
        assertEquals(
            Refinement.Refined(
                PublicCliCommand.PlanCallReplacement(PublicCliWorkspace.Current, PublicCliInput.File("recipe.json"))
            ),
            parsePublicCliArguments(base + listOf("--request", "recipe.json")),
        )
        assertEquals(
            Refinement.Refined(
                PublicCliCommand.PlanCallReplacement(PublicCliWorkspace.Selected("../other"), PublicCliInput.Stdin)
            ),
            parsePublicCliArguments(base + listOf("--request", "-", "--workspace", "../other")),
        )
        for (rest in
            listOf(
                emptyList(),
                listOf("--request"),
                listOf("--request="),
                listOf("--request", "-", "--name", "A"),
                listOf("--name", "A"),
                listOf("--request", "-", "--limit", "5"),
            )) assertTrue(parsePublicCliArguments(base + rest) is Refinement.Rejected, rest.toString())
    }

    @Test
    fun `the recipe comes from stdin or from a file below the start directory`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val recipe = resource("recipe.json")
        Files.writeString(directory.resolve("recipe.json"), recipe)
        val runs = listOf(run(directory, "-", recipe), run(directory, "recipe.json", stdin = ""))

        for (run in runs) {
            assertEquals(PublicShellExit.COMPLETE, run.exit)
            assertEquals(listOf<DaemonCanonicalRead>(DaemonCanonicalRead.CallReplacementPlan(request())), run.reads)
            assertEquals("COMPLETE", run.reply.field("type"))
        }
    }

    /** A plan is complete also when each call stays, because the residue is part of the answer. */
    @Test
    fun `each reply keeps its document and maps to its shell exit`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val recipe = resource("recipe.json")
        for ((rejection, exit) in rejections()) {
            val run =
                run(
                    directory = directory,
                    request = "-",
                    stdin = recipe,
                    outcome = OperationOutcome.Rejected(rejection),
                )
            assertEquals(exit, run.exit, rejection.toString())
            assertEquals("REJECTED_DOCUMENT", run.reply.field("type"))
            assertEquals("REJECTED", run.reply.getValue("document").jsonObject.field("status"))
        }
    }

    /** Each document differs from the valid recipe in one place that Kast cannot honor. */
    @Test
    fun `a document that is not a recipe starts no session`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val cases = Json.parseToJsonElement(resource("invalid-recipes.json"))
        for (case in cases.jsonArray.map { it.jsonObject }) {
            val run = run(directory, "-", case.getValue("recipe").toString())
            assertEquals(PublicShellExit.INPUT, run.exit, case.field("defect"))
            assertTrue(run.reads.isEmpty(), case.field("defect"))
            val absent = case["absent"]?.let { "It has no field $it. " }.orEmpty()
            assertEquals(
                "kast: The document is not a call replacement recipe. ${absent}Compare it with " +
                    "kast describe edit.plan-call-replacement --section examples --json.",
                run.diagnostics.single(),
                case.field("defect"),
            )
        }
        val absent = run(directory, "absent.json", stdin = "")
        assertEquals(PublicShellExit.IO, absent.exit)
        assertTrue(absent.reads.isEmpty())
    }

    @Test
    fun `the installed schema admits each projected reply and no other`() {
        val outcomes =
            listOf(completePlan, OperationOutcome.Complete(envelope(plan(), live()))) +
                rejections().map { (rejection, _) -> OperationOutcome.Rejected(rejection) }
        for (outcome in outcomes) for (detail in ToolOutputDetail.entries) {
            val document = CanonicalCallReplacementPlanCliDocuments.project(outcome).document().present(detail).json()
            assertTrue(ToolResults.validatesOperation(CanonicalOperation.CALL_REPLACEMENT_PLAN, document), "$document")
        }
        val replies = Json.parseToJsonElement(resource("replies.json")).jsonObject
        assertTrue(
            ToolResults.validatesOperation(
                CanonicalOperation.CALL_REPLACEMENT_PLAN,
                replies.getValue("valid").jsonObject,
            )
        )
        for (case in replies.getValue("invalid").jsonArray.map { it.jsonObject }) assertFalse(
            ToolResults.validatesOperation(
                CanonicalOperation.CALL_REPLACEMENT_PLAN,
                case.getValue("document").jsonObject,
            ),
            case.field("defect"),
        )
    }

    private fun resource(name: String): String =
        checkNotNull(javaClass.getResource("/call-replacement-plan/$name")).readText()

    private class Run(
        val exit: PublicShellExit,
        val reply: JsonObject,
        val reads: List<DaemonCanonicalRead>,
        val diagnostics: List<String>,
    )

    // Budget: the Host reply is scripted at the session's canonical-read seam; no child, IDE, or socket.
    private fun run(
        directory: Path,
        request: String,
        stdin: String,
        outcome: PlanOutcome = completePlan,
    ): Run {
        val reads = mutableListOf<DaemonCanonicalRead>()
        val diagnostics = mutableListOf<String>()
        val output =
            preparePublicCli(
                argv = listOf("edit", "plan-call-replacement", "--request", request, "--json"),
                input = ByteArrayInputStream(stdin.toByteArray()),
                directory = directory,
                diagnostic = { diagnostics += it },
                session = { _ -> session(directory, reads, outcome) },
                invoke = { _, _ -> error("The dry run calls no public tool") },
            )
        return Run(
            exit = output.exit,
            reply = Json.parseToJsonElement(output.text).jsonObject,
            reads = reads,
            diagnostics = diagnostics,
        )
    }

    private fun session(directory: Path, reads: MutableList<DaemonCanonicalRead>, outcome: PlanOutcome) =
        KastDirectToolSession(
            tools = emptySet(),
            root = { CanonicalRootDiscovery.Discovered(canonicalRootFixture(directory)) },
            invokePublic = { error("The dry run calls no public tool") },
            beginInvocation = { AutoCloseable {} },
            invokeCommand = { operation ->
                reads += (operation as CommandOperation.Read).read
                when (val projected = CanonicalCallReplacementPlanCliDocuments.project(outcome)) {
                    is ProjectedOperationOutcome.Complete -> CliExit.Complete(projected.document)
                    is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(projected.document)
                    is ProjectedOperationOutcome.Rejected -> CliExit.OperationRejected(projected.document)
                }
            },
        )

    private fun rejections(): List<Pair<CallReplacementPlanRejection, PublicShellExit>> =
        listOf(
            CallReplacementPlanRejection.Recipe(
                CallReplacementRecipeProblemDocument.ARGUMENT_DROPPED,
                old,
                text("fallback"),
            ) to PublicShellExit.INPUT,
            CallReplacementPlanRejection.DeclarationUnsupported(old, UnsupportedDeclarationShapeDocument.EXTENSION) to
                PublicShellExit.INPUT,
            keyRejection(DeclarationKeyRejectionReason.NOT_FOUND) to PublicShellExit.INPUT,
            keyRejection(DeclarationKeyRejectionReason.AMBIGUOUS) to PublicShellExit.INPUT,
            keyRejection(DeclarationKeyRejectionReason.SEARCH_INCOMPLETE) to PublicShellExit.SEMANTIC,
            CallReplacementPlanRejection.SelectionIncomplete(list(RelationLimitationDocument.UNRESOLVED_TARGET)) to
                PublicShellExit.SEMANTIC,
            CallReplacementPlanRejection.SourceRootsNotImported(
                QueryUnimportedSourceRootsDocument.of("/workspace", listOf("app/src/main/kotlin")).refined()
            ) to PublicShellExit.SEMANTIC,
            CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.WORKSPACE_CHANGED) to
                PublicShellExit.SEMANTIC,
        )

    private fun keyRejection(reason: DeclarationKeyRejectionReason) =
        CallReplacementPlanRejection.DeclarationKey(
            key = old,
            reason = reason,
            candidates = list(),
            omittedCandidates = 0,
        )

    /** The same recipe as `call-replacement-plan/recipe.json`. */
    private fun request() = CallReplacementPlanRequest(recipe(), waived = list())

    private fun recipe() =
        CallReplacementRecipeDocument(
            old = old,
            new = key("v1:function:api.fetch:(api.FetchKey)"),
            conditions = list(CallArgumentConditionDocument.ArgumentIsNullLiteral(text("fallback"))),
            arguments =
                list(
                    CallArgumentDocument(
                        text("key"),
                        CallArgumentValueDocument.Construct(
                            key("v1:constructor:api.FetchKey:(kotlin.String)"),
                            list(ConstructorArgumentDocument(text("value"), text("id"))),
                        ),
                    )
                ),
        )

    private fun plan() =
        CallReplacementPlanResult.of(
            changes = list(),
            unchanged =
                list(
                    CallReplacementResidueDocument(
                        site =
                            CallReplacementSiteDocument(
                                file = text("/workspace/src/App.kt"),
                                line = 5,
                                start = ProtocolOffset.parse(90).refined(),
                                end = ProtocolOffset.parse(103).refined(),
                            ),
                        text = text("::legacyFetch"),
                        reason = CallReplacementReasonDocument.PRECONDITION_UNKNOWN,
                        detail = CallReplacementDetailDocument.CALLABLE_REFERENCE,
                    )
                ),
            nameOnly = list(),
            summary = text("1 selected = 0 changed + 1 residue"),
        )

    private fun envelope(result: CallReplacementPlanResult, basis: EvidenceBasis) =
        EvidenceEnvelope(CanonicalOperation.CALL_REPLACEMENT_PLAN.id, basis, result)

    private fun published() = EvidenceBasis.Published(readTestGeneration(1).refined())

    private fun live() =
        EvidenceBasis.Live(
            ReadRootSyntax(FileSystems.getDefault())
                .decode(
                    workspaceRoot = "/workspace",
                    host = UUID.fromString("00000000-0000-0000-0000-000000000001"),
                    epoch = 7,
                    contentView = LiveReadContentView.SAVED_PSI_COMMITTED,
                    version = 1,
                )
                .refined()
        )

    private fun ProjectedOperationOutcome.document(): CanonicalJsonDocument =
        when (this) {
            is ProjectedOperationOutcome.Complete -> document
            is ProjectedOperationOutcome.Qualified -> document
            is ProjectedOperationOutcome.Rejected -> document
        }

    private fun CanonicalJsonDocument.json(): JsonObject = Json.parseToJsonElement(value).jsonObject

    private fun JsonObject.field(name: String): String = getValue(name).jsonPrimitive.content

    private fun key(raw: String) = DeclarationKeyDocument.parse(raw).refined()

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}

private typealias PlanOutcome =
    OperationOutcome<
        CallReplacementPlanResult,
        CallReplacementPlanQualification,
        CallReplacementPlanRejection,
    >
