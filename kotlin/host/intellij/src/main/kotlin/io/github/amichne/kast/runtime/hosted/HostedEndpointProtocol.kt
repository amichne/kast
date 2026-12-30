@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.runtime.hosted

import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRequest
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireDecoding
import io.github.amichne.kast.protocol.wire.WireRequestAdmission
import io.github.amichne.kast.protocol.wire.WireRequestEnvelope
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedClassLookup
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedKotlinSelection
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQualifiedClassSelection
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSupertypeSelection
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

typealias HostedEndpointFailure = io.github.amichne.kast.protocol.contract.HostedEndpointFailure

internal sealed interface HostedRequest {
    val root: CanonicalWorkspaceRoot

    data class Describe(override val root: CanonicalWorkspaceRoot) : HostedRequest

    data class Refresh(
        override val root: CanonicalWorkspaceRoot,
        val command: io.github.amichne.kast.protocol.contract.WorkspaceRefreshCommand,
    ) : HostedRequest

    data class Classes(val lookup: HostedClassLookup) : HostedRequest {
        override val root
            get() = lookup.root
    }

    data class Supertype(val selection: HostedSupertypeSelection) : HostedRequest {
        override val root
            get() = selection.root
    }

    /** Effect-aware requests never enter the read-only dispatch set. */
    sealed interface Change : HostedRequest

    data class PlanChange(override val root: CanonicalWorkspaceRoot, val request: ChangePlanRequest) : Change

    data class ApplyChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeApplyRequest,
    ) : Change

    data class RecoverChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeRecoverRequest,
    ) : Change

    data class RestoreChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeRestoreRequest,
    ) : Change

    data class CleanUp(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeCleanupRequest,
    ) : Change

    sealed interface Read : HostedRequest

    data class Query(override val root: CanonicalWorkspaceRoot, val request: QueryRunRequest) : Read

    data class Source(override val root: CanonicalWorkspaceRoot, val request: SourceReadRequest) : Read

    data class Diagnostic(override val root: CanonicalWorkspaceRoot, val request: DiagnosticCheckRequest) : Read

    data class DeclaredEffectsCheck(
        override val root: CanonicalWorkspaceRoot,
        val request: DeclaredEffectsCheckRequest,
    ) : Read

    data class PlanCallReplacement(
        override val root: CanonicalWorkspaceRoot,
        val request: CallReplacementPlanRequest,
    ) : Read

    data class Inspect(
        override val root: CanonicalWorkspaceRoot,
        val request: InspectionRunRequest,
    ) : Read
}

internal object HostedRequests {
    fun decode(raw: String): Refinement<HostedRequest, HostedEndpointFailure> {
        val rejected = Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
        try {
            val reader = JsonReader(java.io.StringReader(raw)).apply { isLenient = false }
            val json = JsonObject()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                if (
                    json.has(key) ||
                        key !in setOf("type", "root", "name", "file", "offset", "qualifiedName", "document", "approval")
                )
                    return rejected
                if (key == "offset") {
                    if (reader.peek() != JsonToken.NUMBER) return rejected
                    val token = reader.nextString()
                    if (!token.matches(Regex("0|[1-9][0-9]{0,9}"))) return rejected
                    json.addProperty(key, token.toInt())
                } else {
                    if (reader.peek() != JsonToken.STRING) return rejected
                    json.addProperty(key, reader.nextString())
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) return rejected
            fun text(key: String): String {
                val value = json.get(key)
                require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString)
                return value.asString
            }
            val root =
                when (val admitted = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of(text("root")))) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return rejected
                }
            return when (text("type")) {
                "WORKSPACE_REFRESH" -> {
                    if (json.keySet() != setOf("type", "root", "document")) return rejected
                    val command =
                        io.github.amichne.kast.runtime.hosted.workspace.decodeWorkspaceRefreshCommand(text("document"))
                    Refinement.Refined(HostedRequest.Refresh(root, command))
                }
                "CHANGE_APPLY",
                "CHANGE_RECOVER",
                "CHANGE_RESTORE",
                "CHANGE_CLEANUP" -> {
                    val effect = Json.decodeFromString<HostedChangeRequestDocument>(raw)
                    if (effect.root != root.value) return rejected
                    val envelope =
                        when (val admitted = WireRequestEnvelope.admit(text("document"))) {
                            is WireRequestAdmission.Admitted -> admitted.request
                            is WireRequestAdmission.Rejected -> return rejected
                        }
                    when (effect.type) {
                        HostedChangeRequestType.CHANGE_APPLY ->
                            decode(CanonicalOperationWireBindings.changeApply.decodeRequest(envelope)) {
                                HostedRequest.ApplyChange(root, it)
                            }
                        HostedChangeRequestType.CHANGE_RECOVER ->
                            decode(CanonicalOperationWireBindings.changeRecover.decodeRequest(envelope)) {
                                HostedRequest.RecoverChange(root, it)
                            }
                        HostedChangeRequestType.CHANGE_RESTORE ->
                            decode(CanonicalOperationWireBindings.changeRestore.decodeRequest(envelope)) {
                                HostedRequest.RestoreChange(root, it)
                            }
                        HostedChangeRequestType.CHANGE_CLEANUP ->
                            decode(CanonicalOperationWireBindings.changeCleanup.decodeRequest(envelope)) {
                                HostedRequest.CleanUp(root, it)
                            }
                    }
                }
                "QUERY_RUN",
                "SOURCE_READ",
                "DIAGNOSTIC_CHECK",
                "DECLARED_EFFECTS_CHECK",
                "CALL_REPLACEMENT_PLAN",
                "INSPECTION_RUN",
                "CHANGE_PLAN" -> {
                    if (json.keySet() != setOf("type", "root", "document")) return rejected
                    val envelope =
                        when (val admitted = WireRequestEnvelope.admit(text("document"))) {
                            is WireRequestAdmission.Admitted -> admitted.request
                            is WireRequestAdmission.Rejected -> return rejected
                        }
                    when (text("type")) {
                        "CHANGE_PLAN" ->
                            decode(CanonicalOperationWireBindings.changePlan.decodeRequest(envelope)) {
                                HostedRequest.PlanChange(root, it)
                            }
                        "QUERY_RUN" ->
                            decode(CanonicalOperationWireBindings.queryRun.decodeRequest(envelope)) {
                                HostedRequest.Query(root, it)
                            }
                        "SOURCE_READ" ->
                            decode(CanonicalOperationWireBindings.sourceRead.decodeRequest(envelope)) {
                                HostedRequest.Source(root, it)
                            }
                        "DIAGNOSTIC_CHECK" ->
                            decode(CanonicalOperationWireBindings.diagnosticCheck.decodeRequest(envelope)) {
                                HostedRequest.Diagnostic(root, it)
                            }
                        "DECLARED_EFFECTS_CHECK" ->
                            decode(CanonicalOperationWireBindings.declaredEffectsCheck.decodeRequest(envelope)) {
                                HostedRequest.DeclaredEffectsCheck(root, it)
                            }
                        "CALL_REPLACEMENT_PLAN" ->
                            decode(CanonicalOperationWireBindings.callReplacementPlan.decodeRequest(envelope)) {
                                HostedRequest.PlanCallReplacement(root, it)
                            }
                        "INSPECTION_RUN" ->
                            decode(CanonicalOperationWireBindings.inspectionRun.decodeRequest(envelope)) {
                                HostedRequest.Inspect(root, it)
                            }
                        else -> rejected
                    }
                }
                "DESCRIBE" ->
                    if (json.keySet() == setOf("type", "root")) Refinement.Refined(HostedRequest.Describe(root))
                    else rejected
                "CLASS_LOOKUP" -> {
                    if (json.keySet() != setOf("type", "root", "name")) return rejected
                    when (val lookup = HostedClassLookup.parse(root, text("name"))) {
                        is Refinement.Refined -> Refinement.Refined(HostedRequest.Classes(lookup.value))
                        is Refinement.Rejected -> rejected
                    }
                }
                "DIRECT_SUPERTYPE" -> {
                    if (json.keySet() == setOf("type", "root", "qualifiedName")) {
                        return when (val selected = HostedQualifiedClassSelection.parse(root, text("qualifiedName"))) {
                            is Refinement.Refined -> Refinement.Refined(HostedRequest.Supertype(selected.value))
                            is Refinement.Rejected -> rejected
                        }
                    }
                    if (json.keySet() != setOf("type", "root", "file", "offset")) return rejected
                    val offset = json.get("offset").asJsonPrimitive
                    if (!offset.isNumber || !offset.asString.matches(Regex("0|[1-9][0-9]{0,9}"))) return rejected
                    when (val selected = HostedKotlinSelection.parse(root, text("file"), offset.asString.toInt())) {
                        is Refinement.Refined -> Refinement.Refined(HostedRequest.Supertype(selected.value))
                        is Refinement.Rejected -> rejected
                    }
                }
                else -> rejected
            }
        } catch (_: RuntimeException) {
            return rejected
        } catch (_: IOException) {
            return rejected
        }
    }

    private fun <Value> decode(
        value: WireDecoding<Value>,
        request: (Value) -> HostedRequest,
    ): Refinement<HostedRequest, HostedEndpointFailure> =
        when (value) {
            is WireDecoding.Decoded -> request(value.value).admitResponseBudget()
            is WireDecoding.Rejected -> Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
        }

    fun rejected(
        failure: HostedEndpointFailure,
        executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence =
            io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent,
    ): String = Json {
        encodeDefaults = true
    }
        .encodeToString(HostedEndpointRejectionDocument(failure, executionBudget = executionBudget))
}

/** Four-byte network-order length followed by bounded strict UTF-8 JSON; no line ambiguity. */
internal object HostedFrames {
    fun read(input: InputStream, limits: ReadLimits = ReadLimits.Default): Refinement<String, HostedEndpointFailure> =
        try {
            val stream = DataInputStream(input)
            val length = stream.readInt()
            if (length !in 1..limits[ReadLimitParameter.HOST_REQUEST_BYTES].value)
                Refinement.Rejected(HostedEndpointFailure.REQUEST_TOO_LARGE)
            else {
                val bytes = stream.readNBytes(length)
                if (bytes.size != length) Refinement.Rejected(HostedEndpointFailure.REQUEST_INCOMPLETE)
                else
                    Refinement.Refined(
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString()
                    )
            }
        } catch (_: java.io.EOFException) {
            Refinement.Rejected(HostedEndpointFailure.REQUEST_INCOMPLETE)
        } catch (_: java.nio.charset.CharacterCodingException) {
            Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
        } catch (_: IOException) {
            Refinement.Rejected(HostedEndpointFailure.IO_UNAVAILABLE)
        }

    fun write(
        output: OutputStream,
        value: String,
        limits: ReadLimits = ReadLimits.Default,
    ): Refinement<Unit, HostedEndpointFailure> {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > limits[ReadLimitParameter.HOST_RESPONSE_BYTES].value)
            return Refinement.Rejected(HostedEndpointFailure.RESULT_TOO_LARGE)
        DataOutputStream(output).apply {
            writeInt(bytes.size)
            write(bytes)
            flush()
        }
        return Refinement.Refined(Unit)
    }
}

@Serializable
private data class HostedEndpointRejectionDocument(
    val failure: HostedEndpointFailure,
    val type: String = "HOST_REJECTED",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence =
        io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent,
)

@Serializable
private data class HostedChangeRequestDocument(
    val type: HostedChangeRequestType,
    val root: String,
    val document: String,
)

@Serializable
private enum class HostedChangeRequestType {
    CHANGE_APPLY,
    CHANGE_RECOVER,
    CHANGE_RESTORE,
    CHANGE_CLEANUP,
}
