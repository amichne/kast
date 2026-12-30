package io.github.amichne.kast.runtime.hosted

import com.google.gson.JsonObject
import com.intellij.openapi.util.io.toNioPathOrNull
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.wire.AdmittedWireRequest
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireDecoding
import io.github.amichne.kast.protocol.wire.WireRequestAdmission
import io.github.amichne.kast.protocol.wire.WireRequestEnvelope
import io.github.amichne.kast.runtime.hosted.workspace.decodeWorkspaceRefreshCommand
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedClassLookup
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedKotlinSelection
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQualifiedClassSelection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private typealias DecodedWork = Refinement<HostedRequest.Work, HostedEndpointFailure>

/** Reads what the Host does from the admitted fields of one request. */
internal object HostedWork {
    private val invalid = Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
    private val offsetText = Regex("0|[1-9][0-9]{0,9}")

    /** Throws the [IllegalArgumentException] of a field that is missing or has another JSON type. */
    fun decode(json: JsonObject): DecodedWork {
        val path = json.text("root").toNioPathOrNull() ?: return invalid
        return when (val root = CanonicalWorkspaceRoot.fromCanonicalPath(path)) {
            is Refinement.Refined -> decode(root.value, json)
            is Refinement.Rejected -> invalid
        }
    }

    private fun decode(root: CanonicalWorkspaceRoot, json: JsonObject): DecodedWork =
        when (json.text("type")) {
            "WORKSPACE_REFRESH" ->
                json.having("document") {
                    Refinement.Refined(HostedRequest.Refresh(root, decodeWorkspaceRefreshCommand(text("document"))))
                }
            "CHANGE_APPLY",
            "CHANGE_RECOVER",
            "CHANGE_RESTORE",
            "CHANGE_CLEANUP" -> decodeChange(root, json)
            "QUERY_RUN",
            "SOURCE_READ",
            "DIAGNOSTIC_CHECK",
            "DECLARED_EFFECTS_CHECK",
            "CALL_REPLACEMENT_PLAN",
            "INSPECTION_RUN",
            "CHANGE_PLAN" ->
                json.having("document") { envelope(text("document")) { decodeRead(root, text("type"), it) } }
            "DESCRIBE" -> json.having { Refinement.Refined(HostedRequest.Describe(root)) }
            "CLASS_LOOKUP" ->
                json.having("name") { HostedClassLookup.parse(root, text("name")).work(HostedRequest::Classes) }
            "DIRECT_SUPERTYPE" -> decodeSupertype(root, json)
            else -> invalid
        }

    private fun decodeChange(root: CanonicalWorkspaceRoot, json: JsonObject): DecodedWork {
        val effect = Json.decodeFromString<HostedChangeRequestDocument>(json.toString())
        if (effect.root != root.value) return invalid
        return envelope(json.text("document")) { request ->
            when (effect.type) {
                HostedChangeRequestType.CHANGE_APPLY ->
                    CanonicalOperationWireBindings.changeApply.decodeRequest(request).budgeted {
                        HostedRequest.ApplyChange(root, it)
                    }
                HostedChangeRequestType.CHANGE_RECOVER ->
                    CanonicalOperationWireBindings.changeRecover.decodeRequest(request).budgeted {
                        HostedRequest.RecoverChange(root, it)
                    }
                HostedChangeRequestType.CHANGE_RESTORE ->
                    CanonicalOperationWireBindings.changeRestore.decodeRequest(request).budgeted {
                        HostedRequest.RestoreChange(root, it)
                    }
                HostedChangeRequestType.CHANGE_CLEANUP ->
                    CanonicalOperationWireBindings.changeCleanup.decodeRequest(request).budgeted {
                        HostedRequest.CleanUp(root, it)
                    }
            }
        }
    }

    private fun decodeRead(root: CanonicalWorkspaceRoot, type: String, request: AdmittedWireRequest): DecodedWork =
        when (type) {
            "CHANGE_PLAN" ->
                CanonicalOperationWireBindings.changePlan.decodeRequest(request).budgeted {
                    HostedRequest.PlanChange(root, it)
                }
            "QUERY_RUN" ->
                CanonicalOperationWireBindings.queryRun.decodeRequest(request).budgeted {
                    HostedRequest.Query(root, it)
                }
            "SOURCE_READ" ->
                CanonicalOperationWireBindings.sourceRead.decodeRequest(request).budgeted {
                    HostedRequest.Source(root, it)
                }
            "DIAGNOSTIC_CHECK" ->
                CanonicalOperationWireBindings.diagnosticCheck.decodeRequest(request).budgeted {
                    HostedRequest.Diagnostic(root, it)
                }
            "DECLARED_EFFECTS_CHECK" ->
                CanonicalOperationWireBindings.declaredEffectsCheck.decodeRequest(request).budgeted {
                    HostedRequest.DeclaredEffectsCheck(root, it)
                }
            "CALL_REPLACEMENT_PLAN" ->
                CanonicalOperationWireBindings.callReplacementPlan.decodeRequest(request).budgeted {
                    HostedRequest.PlanCallReplacement(root, it)
                }
            "INSPECTION_RUN" ->
                CanonicalOperationWireBindings.inspectionRun.decodeRequest(request).budgeted {
                    HostedRequest.Inspect(root, it)
                }
            else -> invalid
        }

    private fun decodeSupertype(root: CanonicalWorkspaceRoot, json: JsonObject): DecodedWork =
        if (json.has("qualifiedName"))
            json.having("qualifiedName") {
                HostedQualifiedClassSelection.parse(root, text("qualifiedName")).work(HostedRequest::Supertype)
            }
        else
            json.having("file", "offset") {
                val offset = get("offset").asJsonPrimitive
                if (offset.isNumber && offset.asString.matches(offsetText))
                    HostedKotlinSelection.parse(root, text("file"), offset.asString.toInt())
                        .work(HostedRequest::Supertype)
                else invalid
            }

    private fun JsonObject.having(vararg fields: String, work: JsonObject.() -> DecodedWork): DecodedWork =
        if (keySet() == setOf("type", "root", *fields)) work() else invalid

    private fun JsonObject.text(key: String): String {
        val value = get(key)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }

    private fun envelope(document: String, work: (AdmittedWireRequest) -> DecodedWork): DecodedWork =
        when (val admitted = WireRequestEnvelope.admit(document)) {
            is WireRequestAdmission.Admitted -> work(admitted.request)
            is WireRequestAdmission.Rejected -> invalid
        }

    private fun <Value> WireDecoding<Value>.budgeted(work: (Value) -> HostedRequest.Work): DecodedWork =
        when (this) {
            is WireDecoding.Decoded -> work(value).admitResponseBudget()
            is WireDecoding.Rejected -> invalid
        }

    private fun <Value> Refinement<Value, *>.work(work: (Value) -> HostedRequest.Work): DecodedWork =
        when (this) {
            is Refinement.Refined -> Refinement.Refined(work(value))
            is Refinement.Rejected -> invalid
        }
}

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
