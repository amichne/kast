package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.ide.HostClassName
import io.github.amichne.kast.coordinator.ide.HostDescriptor
import io.github.amichne.kast.coordinator.ide.HostDocuments
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectDescription
import io.github.amichne.kast.protocol.contract.IdeProjectOwnership
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.wire.CanonicalHostedContract
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One workspace whose Host can refuse an operation, and a count of the imports that a client asks for. */
internal class RetryCase {
    val root = canonicalRootFixture(Path.of("/workspace"))
    val target =
        IdeProjectTarget("00000000-0000-0000-0000-000000000001", "00000000-0000-0000-0000-000000000002", "/workspace")
    val read = HostOperation.Classes((HostClassName.parse("Subject") as Refinement.Refined).value)
    val completed = HostExchange.Rejected(HostFailure.TRANSPORT_REJECTED)
    var opens = 0
    var invocations = 0

    fun open(request: io.github.amichne.kast.protocol.contract.WorkspaceLifecycleRequest): IdeLifecycleResult {
        check(request is io.github.amichne.kast.protocol.contract.WorkspaceLifecycleRequest.Open)
        opens++
        return IdeLifecycleResult.Opened(target)
    }

    fun inspected(observed: IdeProjectTarget = target): IdeLifecycleResult =
        IdeLifecycleResult.Inspected(
            host = observed.host,
            home = "/idea",
            build = "IU-263.1",
            projects = listOf(IdeProjectDescription(observed, IdeProjectOwnership.MANAGED, 1)),
            compatibility =
                HostedCompatibilityDocument(
                    ideBuild = "263.1.1",
                    kotlinPluginBuild = "263.1.1-IJ",
                    hostedPluginVersion = "0.49.0",
                    hostedContract = CanonicalHostedContract.document,
                ),
        )

    inline fun <reified Document> decode(
        document: Document,
        operation: HostOperation = read,
    ): HostExchange.HostRejected =
        HostDocuments.response(
            raw = Json { encodeDefaults = true }.encodeToString(document).toByteArray(),
            root = root,
            operation = operation,
            descriptor =
                HostDescriptor(
                    (HostedEndpointOwnerPid.parse("1") as Refinement.Refined).value,
                    UUID.fromString(target.host),
                ),
        ) as HostExchange.HostRejected
}

@Serializable
internal data class ModelReloadDocument(
    val type: String = "MODEL_REFRESH_REQUIRED",
    @SerialName("model_inputs") val needs: Long = 3,
)
