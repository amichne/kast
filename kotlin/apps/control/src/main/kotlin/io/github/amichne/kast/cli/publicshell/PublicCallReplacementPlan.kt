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
import io.github.amichne.kast.protocol.contract.ConstructorArgumentDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import java.io.InputStream
import java.nio.file.Path
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Reads the recipe first, so a document that states no recipe starts no session. */
internal fun prepareCallReplacementPlan(
    command: PublicCliCommand.PlanCallReplacement,
    stdin: InputStream,
    directory: Path,
    diagnostic: (String) -> Unit,
    session: (Path) -> KastDirectToolSession?,
): PublicPreparedOutput {
    val document =
        when (val read = readDocument(command.recipe, stdin, directory)) {
            is Refinement.Refined -> read.value
            is Refinement.Rejected -> return rejectInput(read.failure, diagnostic)
        }
    val request =
        try {
            recipeJson.decodeFromJsonElement(CallReplacementPlanRequest.serializer(), document)
        } catch (failure: SerializationException) {
            diagnostic(
                "kast: The document is not a call replacement recipe. ${failure.absentFields()}" +
                    "Compare it with kast describe edit.plan-call-replacement --section examples --json."
            )
            return preparePublicReply(ToolRpcReply.Rejected.publicInput(PublicToolInputFailure.SyntaxRejected))
        }
    return prepareCanonicalRead(
        read = DaemonCanonicalRead.CallReplacementPlan(request),
        workspace = command.workspace,
        directory = directory,
        session = session,
    )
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
        recipeJson.encodeToJsonElement(CallReplacementPlanRequest.serializer(), exampleRecipe()),
    )
}

private fun exampleRecipe() =
    CallReplacementPlanRequest(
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

private fun key(raw: String): DeclarationKeyDocument = DeclarationKeyDocument.parse(raw).authored()

private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).authored()

private fun <Value> List<Value>.bounded(): BoundedProtocolList<Value> = BoundedProtocolList.create(this).authored()

private fun <Value> Refinement<Value, *>.authored(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("The packaged example is invalid: $failure")
    }
