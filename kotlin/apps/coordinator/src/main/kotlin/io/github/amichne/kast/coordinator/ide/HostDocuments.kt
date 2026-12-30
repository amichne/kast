package io.github.amichne.kast.coordinator.ide

import com.networknt.schema.SchemaRegistry
import com.networknt.schema.Specification
import com.networknt.schema.SpecificationVersion
import com.networknt.schema.dialect.Dialect
import com.networknt.schema.keyword.NonValidationKeyword
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.protocol.contract.PresentedWorkspaceRoot
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireDecoding
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.OperationCompletion
import io.github.amichne.kast.protocol.wire.presentation.PreparedOperationRequest
import java.nio.file.Path
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import tools.jackson.core.StreamReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper

class HostDescriptor(
    val owner: HostedEndpointOwnerPid,
    val host: java.util.UUID,
    val application: io.github.amichne.kast.protocol.contract.IdeHostApplicationAdvertisement? = null,
) {
    val hostPid: Long
        get() = owner.value
}

/** Schema authority is retained before response data can become process output. */
object HostDocuments {
    private val mapper =
        JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()
    // The schema owner uses discriminator only as union documentation. The alternatives,
    // required tags and closed properties remain the actual validation constraints.
    val schemaDialect: Dialect =
        Dialect.builder(Specification.getDialect(SpecificationVersion.DRAFT_2020_12))
            .keyword(NonValidationKeyword("discriminator"))
            .build()
    private val registry = SchemaRegistry.withDialect(schemaDialect)

    internal fun compatibility(
        raw: String
    ): Refinement<io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument, HostFailure> =
        when (val admitted = read(raw.toByteArray(), "hosted-endpoint.schema.json")) {
            is Refinement.Rejected -> admitted
            is Refinement.Refined ->
                try {
                    if (admitted.value.path("type").asString() != "KAST_IDE_HOST")
                        Refinement.Rejected(HostFailure.RESPONSE_REJECTED)
                    else
                        Refinement.Refined(
                            Json.decodeFromString<io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument>(
                                admitted.value.path("compatibility").toString()
                            )
                        )
                } catch (_: kotlinx.serialization.SerializationException) {
                    Refinement.Rejected(HostFailure.RESPONSE_REJECTED)
                }
        }

    private fun read(raw: ByteArray, schema: String): Refinement<tools.jackson.databind.JsonNode, HostFailure> =
        readSchema(raw, "/ide-hosted/$schema")

    internal fun readSchema(
        raw: ByteArray,
        resourcePath: String,
    ): Refinement<tools.jackson.databind.JsonNode, HostFailure> {
        return try {
            val resource =
                HostDocuments::class.java.getResourceAsStream(resourcePath)
                    ?: return Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
            val schemaText = resource.bufferedReader().use { it.readText() }
            val node = mapper.readTree(raw)
            if (registry.getSchema(schemaText).validate(node).isEmpty()) {
                if (node.has("execution_budget")) {
                    val _ =
                        Json.decodeFromJsonElement(
                            io.github.amichne.kast.protocol.contract.ExecutionBudgetReport.serializer(),
                            Json.parseToJsonElement(node.get("execution_budget").toString()),
                        )
                }
                Refinement.Refined(node)
            } else Refinement.Rejected(HostFailure.RESPONSE_REJECTED)
        } catch (_: RuntimeException) {
            Refinement.Rejected(HostFailure.RESPONSE_REJECTED)
        } catch (_: java.io.IOException) {
            Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
        }
    }

    fun descriptor(
        raw: ByteArray,
        root: CanonicalRoot,
        socket: Path,
    ): Refinement<HostDescriptor, HostFailure> =
        when (val declared = declaredEndpoint(raw)) {
            is Refinement.Rejected -> declared
            is Refinement.Refined -> declared.value.bind(root, socket)
        }

    internal fun declaredEndpoint(raw: ByteArray): Refinement<DeclaredHostedEndpoint, HostFailure> =
        DeclaredHostedEndpoint.read(raw)

    internal fun recordedOwner(raw: ByteArray): Refinement<RecordedHostedEndpointOwner, HostFailure> =
        RecordedHostedEndpointOwner.read(raw)

    private class ResponseContext(val root: CanonicalRoot, val descriptor: HostDescriptor)

    fun response(
        raw: ByteArray,
        root: CanonicalRoot,
        operation: HostOperation,
        descriptor: HostDescriptor,
    ): HostExchange = responseWithEvidence(raw, root, operation, descriptor).exchange

    internal fun responseWithEvidence(
        raw: ByteArray,
        root: CanonicalRoot,
        operation: HostOperation,
        descriptor: HostDescriptor,
    ): HostDecodedResponse {
        // Duplicate fields and trailing documents fail before either schema or operation decoding.
        val strict =
            try {
                mapper.readTree(raw)
            } catch (_: RuntimeException) {
                return HostDecodedResponse.rejected(HostResponseDecodeFailure.StrictJson)
            } catch (_: java.io.IOException) {
                return HostDecodedResponse.rejected(HostResponseDecodeFailure.StrictJson)
            }
        val context = ResponseContext(root, descriptor)
        val host = read(raw, "hosted-endpoint.schema.json")
        if (host is Refinement.Refined)
            return HostDecodedResponse.fromExchange(hostResponse(host.value, operation, context))
        if (strict.path("type").asString() == "QUERY_PRESENTATION_HEADER") {
            val presentation = read(raw, "query-presentation-header.schema.json")
            return if (presentation is Refinement.Refined)
                HostDecodedResponse.fromExchange(
                    queryPresentationResponse(presentation.value.toString(), operation, context)
                )
            else HostDecodedResponse.fromExchange(responseRejected())
        }
        return when (operation) {
            is HostOperation.Read -> readResponse(raw, operation, context)
            HostOperation.Status -> HostDecodedResponse.fromExchange(responseRejected())
            is HostOperation.Change -> HostDecodedResponse.fromExchange(changeResponse(raw, operation, context))
            is HostOperation.Classes,
            is HostOperation.Supertype -> HostDecodedResponse.fromExchange(legacyResponse(raw, operation, root))
        }
    }

    private fun hostResponse(
        node: tools.jackson.databind.JsonNode,
        operation: HostOperation,
        context: ResponseContext,
    ): HostExchange {
        if (node.path("type").asString() == "HOST_REJECTED") return hostRejected(node.toString())
        if (node.path("type").asString() == "MODEL_REFRESH_REQUIRED")
            return when (val needs = ModelInputRevision.parse(node.path("model_inputs").asLong())) {
                is Refinement.Refined -> modelRefreshRequired(needs.value)
                is Refinement.Rejected -> responseRejected()
            }
        if (operation != HostOperation.Status || node.path("type").asString() != "KAST_IDE_HOST")
            return responseRejected()
        return if (
            node.path("root").asString() == context.root.path.toString() &&
                node.path("hostPid").asLong() == context.descriptor.hostPid &&
                node.path("host").asString() == context.descriptor.host.toString()
        )
            received(node.toString())
        else responseRejected()
    }

    private fun queryPresentationResponse(
        raw: String,
        operation: HostOperation,
        context: ResponseContext,
    ): HostExchange {
        if (operation !is HostOperation.Read || operation.kind != HostReadOperation.QUERY_RUN) return responseRejected()
        val header =
            try {
                Json.decodeFromString<
                    io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderDocument
                >(
                    raw
                )
            } catch (_: kotlinx.serialization.SerializationException) {
                return responseRejected()
            }
        if (!header.hasConsistentOutcome()) return responseRejected()
        val binding = header.binding
        val admitted =
            when (binding) {
                is io.github.amichne.kast.protocol.contract.QuerySemanticHeaderDocumentAuthorityLiveDigest ->
                    binding.workspaceDigest ==
                        io.github.amichne.kast.protocol.contract.QueryWorkspaceDigest.fromRoot(
                            context.root.path.toString()
                        ) &&
                        binding.host.value == context.descriptor.host.toString() &&
                        binding.epoch > 0 &&
                        binding.version == 1L
                io.github.amichne.kast.protocol.contract.QuerySemanticHeaderDocumentAuthorityUnavailable ->
                    header.status ==
                        io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderStatus.REJECTED
                is io.github.amichne.kast.protocol.contract.QuerySemanticHeaderDocumentAuthorityLive,
                is io.github.amichne.kast.protocol.contract.QuerySemanticHeaderDocumentAuthorityRetainedResult -> false
            }
        return if (admitted) HostExchange.Semantic(header.project().relativeTo(context.root.presented()))
        else responseRejected()
    }

    private fun changeResponse(
        raw: ByteArray,
        operation: HostOperation.Change,
        context: ResponseContext,
    ): HostExchange {
        val document = raw.toString(Charsets.UTF_8)
        val decoded =
            when (operation) {
                is HostOperation.Plan -> CanonicalOperationWireBindings.changePlan.decodeOutcome(document)
                is HostOperation.Restore -> CanonicalOperationWireBindings.changeRestore.decodeOutcome(document)
                is HostOperation.Cleanup -> CanonicalOperationWireBindings.changeCleanup.decodeOutcome(document)
                is HostOperation.Mutation ->
                    when (operation.kind) {
                        HostedMutationOperation.CHANGE_APPLY ->
                            CanonicalOperationWireBindings.changeApply.decodeOutcome(document)
                        HostedMutationOperation.CHANGE_RECOVER ->
                            CanonicalOperationWireBindings.changeRecover.decodeOutcome(document)
                    }
            }
        val admitted =
            when (decoded) {
                is WireDecoding.Rejected -> Refinement.Rejected(HostFailure.RESPONSE_REJECTED)
                is WireDecoding.Decoded -> changeEvidence(decoded.value, operation, context)
            }
        return when (admitted) {
            is Refinement.Refined -> completeResponse(operation.request, document, context.root)
            is Refinement.Rejected -> operationRejection(raw, admitted.failure)
        }
    }

    private fun changeEvidence(
        outcome: OperationOutcome<*, *, *>,
        operation: HostOperation.Change,
        context: ResponseContext,
    ) =
        admitHostedChangeOutcome(
            outcome = outcome,
            root = context.root,
            descriptor = context.descriptor,
            operation = operation,
        )

    private fun readResponse(
        raw: ByteArray,
        operation: HostOperation.Read,
        context: ResponseContext,
    ): HostDecodedResponse {
        val document = raw.toString(Charsets.UTF_8)
        return when (val admitted = operation.kind.admitResponse(document, context.root, context.descriptor)) {
            is Refinement.Refined -> completeResponseWithEvidence(operation.request, document, context.root)
            is Refinement.Rejected ->
                HostDecodedResponse.withExchange(
                    operationRejection(raw, admitted.failure.failure),
                    admitted.failure,
                )
        }
    }

    private fun completeResponse(
        request: PreparedOperationRequest,
        document: String,
        root: CanonicalRoot,
    ): HostExchange = completeResponseWithEvidence(request, document, root).exchange

    private fun completeResponseWithEvidence(
        request: PreparedOperationRequest,
        document: String,
        root: CanonicalRoot,
    ): HostDecodedResponse =
        when (val completed = request.complete(document)) {
            is OperationCompletion.Completed ->
                HostDecodedResponse.fromExchange(HostExchange.Semantic(completed.outcome.relativeTo(root.presented())))
            is OperationCompletion.Rejected ->
                HostDecodedResponse.rejected(HostResponseDecodeFailure.Completion(completed.failure))
        }

    /** Only a schema-admitted rejection can cross the boundary before operation authority exists. */
    private fun operationRejection(raw: ByteArray, failure: HostFailure): HostExchange {
        val rejection = read(raw, "hosted-query.schema.json")
        return if (rejection is Refinement.Refined && rejection.value.path("outcome").asString() == "rejected")
            hostRejected(rejection.value.toString())
        else HostExchange.Rejected(failure)
    }

    private fun legacyResponse(
        raw: ByteArray,
        operation: HostOperation,
        root: CanonicalRoot,
    ): HostExchange {
        val node =
            when (val semantic = read(raw, "hosted-query.schema.json")) {
                is Refinement.Refined -> semantic.value
                is Refinement.Rejected -> return HostExchange.Rejected(semantic.failure)
            }
        if (node.path("outcome").asString() == "rejected") return hostRejected(node.toString())
        if (
            node.path("stage").asString() != "RESULT_DETACHED" ||
                node.path("workspaceRoot").asString() != root.path.toString()
        )
            return responseRejected()
        val matches =
            when (operation) {
                is HostOperation.Classes ->
                    node.path("kind").asString() == "classes" && node.path("name").asString() == operation.name.value
                is HostOperation.Supertype ->
                    node.path("kind").asString() == "inheritors" &&
                        node.path("inheritor").path("signature").path("qualifiedIdentity").asString() ==
                            operation.name.value
                else -> false
            }
        return if (matches) received(node.toString()) else responseRejected()
    }

    private fun responseRejected() = HostExchange.Rejected(HostFailure.RESPONSE_REJECTED)

    private fun received(raw: String): HostExchange.Received =
        HostExchange.Received(
            CanonicalJsonDocument.generated(JsonElement.serializer()).create(Json.parseToJsonElement(raw))
        )

    /** The caller of the client sees a plain rejection. Only the client itself uses [needs]. */
    private fun modelRefreshRequired(needs: ModelInputRevision) =
        hostRejected(
            Json.encodeToString(HostedModelRefreshRejection()),
            HostedPresemanticRecovery.ModelReload(needs),
        )

    private fun hostRejected(
        raw: String,
        recovery: HostedPresemanticRecovery = HostedPresemanticRecovery.None,
    ) =
        HostExchange.HostRejected(
            CanonicalJsonDocument.generated(JsonElement.serializer()).create(Json.parseToJsonElement(raw)),
            recovery,
        )
}

@Serializable
private data class HostedModelRefreshRejection(
    @EncodeDefault val type: String = "HOST_REJECTED",
    @EncodeDefault val failure: HostedEndpointFailure = HostedEndpointFailure.MODEL_REFRESH_REQUIRED,
)

/** Every transport presents one admitted workspace's files relative to its canonical root. */
private fun CanonicalRoot.presented(): PresentedWorkspaceRoot = PresentedWorkspaceRoot.fromCanonical(path.toString())

/** A well-formed wire outcome still must belong to this exact admitted live host. */
fun admitLiveEvidence(
    basis: EvidenceBasis,
    root: CanonicalRoot,
    descriptor: HostDescriptor,
): Refinement<Unit, HostFailure> =
    when (val admitted = admitResponseBasis(basis, root, descriptor)) {
        is Refinement.Refined -> admitted
        is Refinement.Rejected -> Refinement.Rejected(admitted.failure.failure)
    }
