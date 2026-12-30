package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.coordinator.runtime.PreparedWorkspace
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.HostedCompatibilityRequirements
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.protocol.wire.presentation.HostedRequestEffect
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/** Read-only descriptor admission and one exact-socket exchange. No runtime startup dependency. */
class HostSocketClient
internal constructor(
    private val home: Path,
    private val limits: ReadLimits,
    private val exchangeMillis: Long,
    private val debug: io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch =
        io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch.DISABLED,
    private val deployment: Refinement<SelectedLifecycleDeployment, HostFailure> =
        Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED),
    private val policyLoader: () -> Refinement<HostedCompatibilityRequirements, HostFailure>,
) : HostClient {
    constructor(
        home: Path,
        limits: ReadLimits = ReadLimits.Default,
        exchangeMillis: Long = limits[ReadLimitParameter.CLIENT_EXCHANGE_MILLIS].value.toLong(),
        debug: io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch =
            io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch.DISABLED,
    ) : this(home, limits, exchangeMillis, debug, policyLoader = ::requiredHostedCompatibilityPolicy)

    constructor(
        home: Path,
        configuration: io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration,
    ) : this(
        home,
        configuration.readLimits,
        configuration.readLimits[ReadLimitParameter.CLIENT_EXCHANGE_MILLIS].value.toLong(),
        configuration.debug,
        configuredSemanticDeployment(home, configuration),
        ::requiredHostedCompatibilityPolicy,
    )

    private val observations = java.util.concurrent.ConcurrentHashMap<CanonicalRoot, HostedServiceObservation>()
    private val policyLock = Any()
    private var requiredPolicy: RequiredPolicy = RequiredPolicy.Unloaded

    private sealed interface RequiredPolicy {
        data object Unloaded : RequiredPolicy

        data class Loaded(val requirements: HostedCompatibilityRequirements) : RequiredPolicy
    }

    private fun requiredHostedPolicy(): Refinement<HostedCompatibilityRequirements, HostFailure> =
        synchronized(policyLock) {
            when (val policy = requiredPolicy) {
                RequiredPolicy.Unloaded ->
                    when (val loaded = policyLoader()) {
                        is Refinement.Refined -> {
                            requiredPolicy = RequiredPolicy.Loaded(loaded.value)
                            loaded
                        }
                        is Refinement.Rejected -> loaded
                    }
                is RequiredPolicy.Loaded -> Refinement.Refined(policy.requirements)
            }
        }

    internal fun latestObservation(root: CanonicalRoot): HostedServiceObservation =
        observations[root] ?: HostedServiceObservation.Unavailable(root, HostFailure.HOST_UNAVAILABLE)

    /** A bounded fresh observation of known hosts; this never starts IDEA or prepares a workspace. */
    fun observedHosts(knownRoots: List<CanonicalRoot>): List<HostedServiceObservation> {
        val roots = knownRoots.distinct().sortedBy { it.path.toString() }
        val deadline = System.nanoTime() + HOST_STATUS_TOTAL_NANOS
        return roots.map { root ->
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining < 1) HostedServiceObservation.Unavailable(root, HostFailure.DEADLINE_EXCEEDED)
            else observeHost(root, minOf(HOST_STATUS_EXCHANGE_MILLIS, remaining))
        }
    }

    private fun observeHost(root: CanonicalRoot, exchangeMillis: Long): HostedServiceObservation =
        when (val admitted = admitObservedHostedRoot(root.path)) {
            is Refinement.Rejected -> HostedServiceObservation.Unavailable(root, admitted.failure)
            is Refinement.Refined -> {
                val client =
                    HostSocketClient(
                        home,
                        limits,
                        exchangeMillis,
                        debug,
                        deployment,
                        ::requiredHostedCompatibilityPolicy,
                    )
                val _ = client.query(admitted.value, HostOperation.Status)
                client.latestObservation(admitted.value)
            }
        }

    override fun query(root: CanonicalRoot, operation: HostOperation): HostExchange =
        query(HostTarget.Discovered(root), operation)

    internal fun queryPrepared(workspace: PreparedWorkspace, operation: HostOperation): HostExchange =
        query(HostTarget.Prepared(workspace), operation)

    private fun query(target: HostTarget, operation: HostOperation): HostExchange =
        when (val selected = deployment) {
            is Refinement.Rejected -> HostExchange.Rejected(selected.failure)
            is Refinement.Refined -> querySelected(target, operation, selected.value)
        }

    private fun querySelected(
        target: HostTarget,
        operation: HostOperation,
        selected: SelectedLifecycleDeployment,
    ): HostExchange {
        val answer =
            try {
                val root = target.root
                val endpointHome =
                    when (selected) {
                        is SelectedLifecycleDeployment.Headless -> selected.installation.userHome
                    }
                val directory =
                    io.github.amichne.kast.distribution.contract.HostedEndpointPaths.directory(
                        endpointHome,
                        io.github.amichne.kast.distribution.contract.HostedEndpointPaths.Family.SEMANTIC,
                        root.path.toString(),
                    )
                val socket = directory.resolve("host.sock")
                when (
                    val descriptor =
                        observeHostStage(HostStage.DESCRIPTOR_ADMISSION) {
                            descriptor(directory, root, socket)
                        }
                ) {
                    is Refinement.Refined ->
                        when (val admitted = admitSemanticDeployment(selected, descriptor.value)) {
                            is Refinement.Rejected -> HostExchange.Rejected(admitted.failure)
                            is Refinement.Refined -> exchange(target, operation, admitted.value, socket)
                        }
                    is Refinement.Rejected -> HostExchange.Rejected(descriptor.failure)
                }
            } catch (_: java.io.IOException) {
                HostExchange.Rejected(HostFailure.HOST_UNAVAILABLE)
            } catch (_: SecurityException) {
                HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED)
            } catch (_: UnsupportedOperationException) {
                HostExchange.Rejected(HostFailure.HOST_UNAVAILABLE)
            }
        if (answer is HostExchange.Rejected && answer.failure != HostFailure.COMPATIBILITY_REJECTED)
            observations[target.root] = HostedServiceObservation.Unavailable(target.root, answer.failure)
        return answer
    }

    private fun exchange(
        target: HostTarget,
        operation: HostOperation,
        descriptor: HostDescriptor,
        socket: Path,
    ): HostExchange {
        if (target is HostTarget.Prepared && descriptor.host != target.workspace.project)
            return HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED)
        val incarnation =
            HostedSocketIncarnation(
                Files.readAttributes(socket, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
                    ?: return HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED)
            )
        val described =
            observeHostStage(HostStage.STATUS_EXCHANGE) {
                exchange(target.root, HostOperation.Status, descriptor, socket, incarnation)
            }
        if (described !is HostExchange.Received) return described
        when (val admitted = admitCompatibility(target.root, descriptor, described)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return HostExchange.Rejected(admitted.failure)
        }
        return if (operation == HostOperation.Status) described
        else
            observeHostStage(HostStage.OPERATION_EXCHANGE) {
                exchange(target.root, operation, descriptor, socket, incarnation)
            }
    }

    private fun admitCompatibility(
        root: CanonicalRoot,
        descriptor: HostDescriptor,
        described: HostExchange.Received,
    ): Refinement<Unit, HostFailure> {
        val metadata =
            when (val parsed = HostDocuments.compatibility(described.document.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return parsed
            }
        val policy =
            when (val defined = requiredHostedPolicy()) {
                is Refinement.Refined -> defined.value
                is Refinement.Rejected -> return defined
            }
        when (val admission = policy.admit(metadata)) {
            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityAdmission.Admitted ->
                observations[root] = HostedServiceObservation.Compatible(root, descriptor, admission.compatibility)
            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityAdmission.Rejected -> {
                val version =
                    when (
                        val parsed =
                            io.github.amichne.kast.protocol.contract.HostedPluginVersion.parse(
                                metadata.hostedPluginVersion
                            )
                    ) {
                        is Refinement.Refined -> parsed.value
                        is Refinement.Rejected -> return Refinement.Rejected(HostFailure.RESPONSE_REJECTED)
                    }
                observations[root] =
                    HostedServiceObservation.Incompatible(
                        root,
                        descriptor,
                        admission.failure,
                        io.github.amichne.kast.protocol.contract.HostProvenance(version),
                    )
                return Refinement.Rejected(HostFailure.COMPATIBILITY_REJECTED)
            }
        }
        return Refinement.Refined(Unit)
    }

    private fun descriptor(
        directory: Path,
        root: CanonicalRoot,
        socket: Path,
    ): Refinement<HostDescriptor, HostFailure> {
        if (!Files.exists(directory, NOFOLLOW_LINKS)) return Refinement.Rejected(HostFailure.HOST_UNAVAILABLE)
        if (
            directory.toRealPath() != directory ||
                Files.getOwner(directory) != Files.getOwner(home) ||
                Files.getPosixFilePermissions(directory) != PosixFilePermissions.fromString("rwx------")
        ) {
            return Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
        }
        val descriptor = directory.resolve("endpoint.json")
        if (!Files.exists(descriptor, NOFOLLOW_LINKS)) return Refinement.Rejected(HostFailure.HOST_UNAVAILABLE)
        if (!Files.isRegularFile(descriptor, NOFOLLOW_LINKS))
            return Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
        val metadata =
            Files.newInputStream(descriptor, NOFOLLOW_LINKS).use {
                it.readNBytes(limits[ReadLimitParameter.HOST_DESCRIPTOR_BYTES].value + 1)
            }
        if (metadata.size > limits[ReadLimitParameter.HOST_DESCRIPTOR_BYTES].value) {
            return Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
        }
        return HostDocuments.descriptor(metadata, root, socket)
    }

    private fun exchange(
        root: CanonicalRoot,
        operation: HostOperation,
        descriptor: HostDescriptor,
        socket: Path,
        incarnation: HostedSocketIncarnation,
    ): HostExchange {
        val attributes = Files.readAttributes(socket, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val key = attributes.fileKey() ?: return HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED)
        if (!attributes.isOther || attributes.isSymbolicLink || key != incarnation.key) {
            return HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED)
        }
        val request = operation.encodeControlRequest(root)
        if (request.size > limits[ReadLimitParameter.HOST_REQUEST_BYTES].value) {
            return HostExchange.Rejected(HostFailure.REQUEST_TOO_LARGE)
        }
        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            val deadline =
                WireIoDeadline(
                    channel,
                    (ElapsedTimeLimitMillis.parse(exchangeMillis) as Refinement.Refined).value,
                )
            val answer =
                try {
                    channel.connect(UnixDomainSocketAddress.of(socket))
                    if (
                        Files.readAttributes(socket, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() != key
                    ) {
                        HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED)
                    } else channel.exchangeResponse(request, root, operation, descriptor, deadline)
                } catch (_: java.io.IOException) {
                    HostExchange.Rejected(HostFailure.TRANSPORT_REJECTED)
                } finally {
                    val _ = deadline.finish()
                }
            return if (deadline.finish() == WireRequestOutcome.TIMED_OUT) {
                HostExchange.Rejected(HostFailure.DEADLINE_EXCEEDED)
            } else answer
        }
    }

    private fun SocketChannel.exchangeResponse(
        request: ByteArray,
        root: CanonicalRoot,
        operation: HostOperation,
        descriptor: HostDescriptor,
        deadline: WireIoDeadline,
    ): HostExchange {
        write(this, request)
        return if (operation.runnerControlsResponse() && deadline.finish() == WireRequestOutcome.TIMED_OUT)
            HostExchange.Rejected(HostFailure.DEADLINE_EXCEEDED)
        else response(this, root, operation, descriptor)
    }

    private fun write(channel: SocketChannel, request: ByteArray) {
        java.io.DataOutputStream(Channels.newOutputStream(channel)).apply {
            writeInt(request.size)
            write(request)
            flush()
        }
    }

    private fun response(
        channel: SocketChannel,
        root: CanonicalRoot,
        operation: HostOperation,
        descriptor: HostDescriptor,
    ): HostExchange {
        return readHostResponse(
            input = java.io.DataInputStream(Channels.newInputStream(channel)),
            limits = limits,
            observer = JsonLineHostResponseObserver(descriptor, operation, System.err, debug),
        ) { bytes ->
            HostDocuments.responseWithEvidence(bytes, root, operation, descriptor)
        }
    }
}

private fun HostOperation.runnerControlsResponse(): Boolean =
    when (this) {
        is HostOperation.Read ->
            when (val effect = request.hostedEffect) {
                is HostedRequestEffect.QueryRun -> effect.executionMode == QueryExecutionModeDocument.RUNNER_CONTROLLED
                is HostedRequestEffect.Operation -> effect.operation in WHOLE_SELECTION_READS
                HostedRequestEffect.ChangeRestore,
                HostedRequestEffect.ChangeCleanup,
                is HostedRequestEffect.ChangePlan,
                is HostedRequestEffect.ChangeApply,
                is HostedRequestEffect.ChangeRecover -> false
            }
        HostOperation.Status,
        is HostOperation.Classes,
        is HostOperation.Supertype -> false
        is HostOperation.Change ->
            when (this) {
                // A cleanup inspects its whole selection before it writes.
                is HostOperation.Cleanup -> true
                is HostOperation.Plan,
                is HostOperation.Restore,
                is HostOperation.Mutation -> false
            }
    }

/** A part of the answer is worth nothing here, so the Host reads to the end without a deadline of its own. */
private val WHOLE_SELECTION_READS = setOf(CanonicalOperation.CALL_REPLACEMENT_PLAN, CanonicalOperation.INSPECTION_RUN)

/** Re-prove the exact physical settings owner; neither aliases nor a nearest ancestor can replace it. */
internal fun admitObservedHostedRoot(path: Path): Refinement<CanonicalRoot, HostFailure> =
    when (val discovered = FilesystemCanonicalRootDiscovery.discover(path)) {
        is CanonicalRootDiscovery.Discovered ->
            if (discovered.root.path == path) Refinement.Refined(discovered.root)
            else Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED)
        is CanonicalRootDiscovery.Rejected -> Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED)
    }

private const val HOST_STATUS_TOTAL_NANOS = 750_000_000L
private const val HOST_STATUS_EXCHANGE_MILLIS = 500L

/** The filesystem identity admitted by the live describe exchange also fences its operation connection. */
private class HostedSocketIncarnation(val key: Any)

private sealed interface HostTarget {
    val root: CanonicalRoot

    data class Discovered(override val root: CanonicalRoot) : HostTarget

    data class Prepared(val workspace: PreparedWorkspace) : HostTarget {
        override val root: CanonicalRoot
            get() = workspace.root
    }
}
