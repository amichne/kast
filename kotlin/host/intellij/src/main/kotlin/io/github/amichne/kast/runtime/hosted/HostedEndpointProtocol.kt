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
import io.github.amichne.kast.protocol.contract.ModelBinding
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.modelBinding
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputDemand
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedClassLookup
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSupertypeSelection
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

typealias HostedEndpointFailure = io.github.amichne.kast.protocol.contract.HostedEndpointFailure

internal sealed interface HostedRequest {
    val root: CanonicalWorkspaceRoot

    /** What the Host does. */
    val work: Work

    /** The changes of the Gradle model inputs that the imported model must contain. */
    val demand: ModelInputDemand

    /** The Host answered [work] with the change that it needs, and an import came in between. */
    data class Repeated(override val work: ModelReader, val needs: ModelInputRevision) : HostedRequest {
        override val root
            get() = work.root

        override val demand
            get() = ModelInputDemand.Before(needs)
    }

    /** A new request needs each change that came before it. */
    sealed interface Work : HostedRequest {
        override val work: Work
            get() = this

        override val demand: ModelInputDemand
            get() = ModelInputDemand.Latest
    }

    /** Work that reads the imported model and changes nothing, so that a client can send it again. */
    sealed interface ModelReader : Work

    /** Work that writes, or takes back, the edit of a plan that the imported model gave. */
    sealed interface PlannedChange : Change {
        override val demand: ModelInputDemand
            get() = ModelInputDemand.EarlierAnswer
    }

    data class Describe(override val root: CanonicalWorkspaceRoot) : Work

    data class Refresh(
        override val root: CanonicalWorkspaceRoot,
        val command: io.github.amichne.kast.protocol.contract.WorkspaceRefreshCommand,
    ) : Work

    data class Classes(val lookup: HostedClassLookup) : ModelReader {
        override val root
            get() = lookup.root
    }

    data class Supertype(val selection: HostedSupertypeSelection) : ModelReader {
        override val root
            get() = selection.root
    }

    /** Effect-aware requests never enter the read-only dispatch set. */
    sealed interface Change : Work

    data class PlanChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangePlanRequest,
    ) : Change, ModelReader

    data class ApplyChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeApplyRequest,
    ) : PlannedChange

    data class RecoverChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeRecoverRequest,
    ) : PlannedChange

    data class RestoreChange(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeRestoreRequest,
    ) : Change, ModelReader

    data class CleanUp(
        override val root: CanonicalWorkspaceRoot,
        val request: ChangeCleanupRequest,
    ) : Change, ModelReader

    sealed interface Read : ModelReader

    data class Query(override val root: CanonicalWorkspaceRoot, val request: QueryRunRequest) : Read {
        override val demand: ModelInputDemand
            get() = request.modelBinding().demand()
    }

    data class Source(override val root: CanonicalWorkspaceRoot, val request: SourceReadRequest) : Read {
        override val demand: ModelInputDemand
            get() = request.modelBinding().demand()
    }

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

private fun ModelBinding.demand(): ModelInputDemand =
    when (this) {
        ModelBinding.NAMED_SUBJECT,
        ModelBinding.EXACT_REFERENCE,
        ModelBinding.RETAINED_PART -> ModelInputDemand.Latest
        ModelBinding.EARLIER_ANSWER -> ModelInputDemand.EarlierAnswer
    }

internal object HostedRequests {
    private const val MODEL_INPUTS = "modelInputs"
    private val FIELDS =
        setOf("type", "root", "name", "file", "offset", "qualifiedName", "document", "approval", MODEL_INPUTS)

    fun decode(raw: String): Refinement<HostedRequest, HostedEndpointFailure> {
        val rejected = Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
        try {
            val reader = JsonReader(java.io.StringReader(raw)).apply { isLenient = false }
            val json = JsonObject()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                if (json.has(key) || key !in FIELDS) return rejected
                if (key == "offset" || key == MODEL_INPUTS) {
                    if (reader.peek() != JsonToken.NUMBER) return rejected
                    val token = reader.nextString()
                    if (!token.matches(Regex("0|[1-9][0-9]{0,9}"))) return rejected
                    if (key == MODEL_INPUTS) json.addProperty(key, token.toLong())
                    else json.addProperty(key, token.toInt())
                } else {
                    if (reader.peek() != JsonToken.STRING) return rejected
                    json.addProperty(key, reader.nextString())
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) return rejected
            val needs = json.remove(MODEL_INPUTS) ?: return HostedWork.decode(json)
            return when (val admitted = ModelInputRevision.parse(needs.asLong)) {
                is Refinement.Refined -> HostedWork.decode(json).repeated(admitted.value)
                is Refinement.Rejected -> rejected
            }
        } catch (_: RuntimeException) {
            return rejected
        } catch (_: IOException) {
            return rejected
        }
    }

    private fun Refinement<HostedRequest.Work, HostedEndpointFailure>.repeated(
        needs: ModelInputRevision
    ): Refinement<HostedRequest, HostedEndpointFailure> =
        when (this) {
            is Refinement.Refined ->
                when (val work = value) {
                    is HostedRequest.ModelReader -> Refinement.Refined(HostedRequest.Repeated(work, needs))
                    is HostedRequest.Describe,
                    is HostedRequest.Refresh,
                    is HostedRequest.ApplyChange,
                    is HostedRequest.RecoverChange -> Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
                }
            is Refinement.Rejected -> this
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
