package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.coordinator.query.PublicToolExample
import io.github.amichne.kast.coordinator.query.PublicToolInputFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallArgumentConditionDocument
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.ConstructorArgumentDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.WaivedCallDocument
import java.io.InputStream
import java.nio.file.Path
import java.time.LocalDate
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Where a plan runs, and what it reads beside its command and the recipe. */
internal class PublicCallReplacementPlan(
    val directory: Path,
    val session: (Path) -> KastDirectToolSession?,
    val today: () -> LocalDate,
    val diagnostic: (String) -> Unit,
) {
    fun reject(failure: PublicCliInputFailure): PublicPreparedOutput = rejectInput(failure, diagnostic)

    /** Reads each file first, so a document that states no recipe or no rule starts no session. */
    fun prepare(command: PublicCliCommand.PlanCallReplacement, stdin: InputStream): PublicPreparedOutput {
        val recipe =
            when (val read = readRecipe(command.recipe, stdin, this)) {
                is Refinement.Rejected -> return read.failure
                is Refinement.Refined -> read.value
            }
        return when (val waivers = command.waivers) {
            PublicCliWaivers.None ->
                prepareCanonicalRead(
                    read = DaemonCanonicalRead.CallReplacementPlan(CallReplacementPlanRequest(recipe, noWaivedCalls)),
                    workspace = command.workspace,
                    directory = directory,
                    session = session,
                )
            is PublicCliWaivers.OfRule ->
                prepareWaivedPlan(recipe = recipe, waivers = waivers, workspace = command.workspace, plan = this)
        }
    }
}

private fun readRecipe(
    input: PublicCliInput.Document,
    stdin: InputStream,
    plan: PublicCallReplacementPlan,
): Refinement<CallReplacementRecipeDocument, PublicPreparedOutput> =
    when (val read = readDocument(input, stdin, plan.directory)) {
        is Refinement.Rejected -> Refinement.Rejected(plan.reject(read.failure))
        is Refinement.Refined ->
            try {
                Refinement.Refined(
                    recipeJson.decodeFromJsonElement(CallReplacementRecipeDocument.serializer(), read.value)
                )
            } catch (failure: SerializationException) {
                plan.diagnostic(
                    "kast: The document is not a call replacement recipe. ${failure.absentFields()}" +
                        "Compare it with kast describe edit.plan-call-replacement --section examples --json."
                )
                Refinement.Rejected(
                    preparePublicReply(ToolRpcReply.Rejected.publicInput(PublicToolInputFailure.SyntaxRejected))
                )
            }
    }

@OptIn(ExperimentalSerializationApi::class)
private fun SerializationException.absentFields(): String =
    when (this) {
        is MissingFieldException -> "It has no field ${missingFields.joinToString { "\"$it\"" }}. "
        else -> ""
    }

/** An unknown field is a rule that Kast cannot honor, so it rejects the recipe. */
private val recipeJson = Json { ignoreUnknownKeys = false }

internal val callReplacementExample: PublicToolExample by lazy {
    PublicToolExample(
        "Replace legacyFetch(id, null) with fetch(FetchKey(id)), and keep each call with another second argument",
        recipeJson.encodeToJsonElement(CallReplacementRecipeDocument.serializer(), exampleRecipe()),
    )
}

private fun exampleRecipe() =
    CallReplacementRecipeDocument(
        old = key("v1:function:com.example.legacy.legacyFetch:(kotlin.String,kotlin.String?)"),
        new = key("v1:function:com.example.api.fetch:(com.example.api.FetchKey)"),
        conditions = listOf(CallArgumentConditionDocument.ArgumentIsNullLiteral(text("fallback"))).bounded(),
        arguments =
            listOf(
                    CallArgumentDocument(
                        text("key"),
                        CallArgumentValueDocument.Construct(
                            key("v1:constructor:com.example.api.FetchKey:(kotlin.String)"),
                            listOf(ConstructorArgumentDocument(text("value"), text("id"))).bounded(),
                        ),
                    )
                )
                .bounded(),
    )

private val noWaivedCalls: BoundedProtocolList<WaivedCallDocument> = emptyList<WaivedCallDocument>().bounded()

private fun key(raw: String): DeclarationKeyDocument = DeclarationKeyDocument.parse(raw).authored()

private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).authored()

private fun <Value> List<Value>.bounded(): BoundedProtocolList<Value> = BoundedProtocolList.create(this).authored()

private fun <Value> Refinement<Value, *>.authored(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("The packaged example is invalid: $failure")
    }
