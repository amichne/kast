@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val controlJson = Json { encodeDefaults = true }

@Serializable private data class DescribeRequest(val root: String, val type: String = "DESCRIBE")

@Serializable
private data class ClassLookupRequest(
    val root: String,
    val name: String,
    @EncodeDefault(NEVER) val modelInputs: ModelInputRevision? = null,
    val type: String = "CLASS_LOOKUP",
)

@Serializable
private data class SupertypeRequest(
    val root: String,
    val qualifiedName: String,
    @EncodeDefault(NEVER) val modelInputs: ModelInputRevision? = null,
    val type: String = "DIRECT_SUPERTYPE",
)

@Serializable
private data class PlanRequest(
    val root: String,
    val document: String,
    @EncodeDefault(NEVER) val modelInputs: ModelInputRevision? = null,
    val type: String = "CHANGE_PLAN",
)

@Serializable
private data class RestoreRequest(
    val root: String,
    val document: String,
    @EncodeDefault(NEVER) val modelInputs: ModelInputRevision? = null,
    val type: String = "CHANGE_RESTORE",
)

@Serializable
private data class CleanupRequest(
    val root: String,
    val document: String,
    @EncodeDefault(NEVER) val modelInputs: ModelInputRevision? = null,
    val type: String = "CHANGE_CLEANUP",
)

@Serializable
private data class MutationRequest(
    val root: String,
    val type: HostedMutationOperation,
    val document: String,
)

@Serializable
private data class ReadRequest(
    val root: String,
    val type: HostReadOperation,
    val document: String,
    @EncodeDefault(NEVER) val modelInputs: ModelInputRevision? = null,
)

fun HostAttempt.encodeControlRequest(root: CanonicalRoot): ByteArray {
    val path = root.path.toString()
    // A field that a document leaves out is null in these documents only.
    val needs =
        when (this) {
            is HostAttempt.First,
            is HostAttempt.AfterMove -> null
            is HostAttempt.AfterImport -> needs
        }
    val encoded =
        when (val operation = operation) {
            HostOperation.Status -> controlJson.encodeToString(DescribeRequest(path))
            is HostOperation.Classes ->
                controlJson.encodeToString(ClassLookupRequest(path, operation.name.value, needs))
            is HostOperation.Supertype ->
                controlJson.encodeToString(SupertypeRequest(path, operation.name.value, needs))
            is HostOperation.Plan -> controlJson.encodeToString(PlanRequest(path, operation.request.document, needs))
            is HostOperation.Restore ->
                controlJson.encodeToString(RestoreRequest(path, operation.request.document, needs))
            is HostOperation.Cleanup ->
                controlJson.encodeToString(CleanupRequest(path, operation.request.document, needs))
            is HostOperation.Mutation ->
                controlJson.encodeToString(MutationRequest(path, operation.kind, operation.request.document))
            is HostOperation.Read ->
                controlJson.encodeToString(
                    ReadRequest(
                        root = path,
                        type = operation.kind,
                        document = operation.request.document,
                        modelInputs = needs,
                    )
                )
        }
    return encoded.encodeToByteArray()
}
