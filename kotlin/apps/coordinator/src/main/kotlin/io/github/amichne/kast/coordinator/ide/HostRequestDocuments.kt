package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val controlJson = Json { encodeDefaults = true }

@Serializable private data class DescribeRequest(val root: String, val type: String = "DESCRIBE")

@Serializable
private data class ClassLookupRequest(val root: String, val name: String, val type: String = "CLASS_LOOKUP")

@Serializable
private data class SupertypeRequest(val root: String, val qualifiedName: String, val type: String = "DIRECT_SUPERTYPE")

@Serializable private data class PlanRequest(val root: String, val document: String, val type: String = "CHANGE_PLAN")

@Serializable
private data class RestoreRequest(val root: String, val document: String, val type: String = "CHANGE_RESTORE")

@Serializable
private data class CleanupRequest(val root: String, val document: String, val type: String = "CHANGE_CLEANUP")

@Serializable
private data class MutationRequest(
    val root: String,
    val type: HostedMutationOperation,
    val document: String,
)

@Serializable private data class ReadRequest(val root: String, val type: HostReadOperation, val document: String)

fun HostOperation.encodeControlRequest(root: CanonicalRoot): ByteArray {
    val path = root.path.toString()
    val encoded =
        when (this) {
            HostOperation.Status -> controlJson.encodeToString(DescribeRequest(path))
            is HostOperation.Classes -> controlJson.encodeToString(ClassLookupRequest(path, name.value))
            is HostOperation.Supertype -> controlJson.encodeToString(SupertypeRequest(path, name.value))
            is HostOperation.Plan -> controlJson.encodeToString(PlanRequest(path, request.document))
            is HostOperation.Restore -> controlJson.encodeToString(RestoreRequest(path, request.document))
            is HostOperation.Cleanup -> controlJson.encodeToString(CleanupRequest(path, request.document))
            is HostOperation.Mutation -> controlJson.encodeToString(MutationRequest(path, kind, request.document))
            is HostOperation.Read -> controlJson.encodeToString(ReadRequest(path, kind, request.document))
        }
    return encoded.toByteArray(Charsets.UTF_8)
}
