package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedEndpointPaths
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.io.IOException
import java.net.ConnectException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Proof that the Host which wrote the IDE marker ended without a stop, so it left no retirement receipt. IntelliJ
 * treats its marker as stale when the socket that `.port` names refuses a connection and the marked PID is absent. A
 * refused socket and a free endpoint lease are kernel facts that a Host in another PID namespace cannot hide; an absent
 * PID alone is not proof. Every fact must still hold after the probe, while this process holds both endpoint leases, so
 * no Host can start in between.
 */
internal fun confirmExitedProfile(
    container: AdmittedContainer,
    report: (ContainerStage, ContainerStageOutcome) -> Unit,
): Refinement<Unit, ContainerFailure> {
    report(ContainerStage.PROFILE_LOCK_EXIT_PROOF, ContainerStageOutcome.STARTED)
    val proved = containerFiles { exitedProfile(container) }
    report(
        ContainerStage.PROFILE_LOCK_EXIT_PROOF,
        when (proved) {
            is Refinement.Refined -> ContainerStageOutcome.COMPLETED
            is Refinement.Rejected -> ContainerStageOutcome.REJECTED
        },
    )
    return proved
}

private fun exitedProfile(container: AdmittedContainer): Refinement<Unit, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val selected = selectedContainerPlugins(container)
    if (selected !is Refinement.Refined) return rejected
    val profile = selected.value.parent
    val before =
        when (val marked = exitedMarker(container, profile)) {
            is Refinement.Refined -> marked.value
            is Refinement.Rejected -> return marked
        }
    val lifecycle = recoveryEndpoint(container, HostedEndpointPaths.Family.LIFECYCLE)
    val semantic = recoveryEndpoint(container, HostedEndpointPaths.Family.SEMANTIC)
    // An ended Host leaves its descriptor and socket. The held lease proves that no Host serves them.
    return withHeldEndpoint(lifecycle, EndpointFiles.RETAINED) {
        withHeldEndpoint(semantic, EndpointFiles.RETAINED) {
            val probed = probeIdeSocket(before.socket.path)
            val after = exitedMarker(container, profile)
            when (probed) {
                IdeSocket.REFUSED -> if (after == Refinement.Refined(before)) Refinement.Refined(Unit) else rejected
                IdeSocket.ANSWERED,
                IdeSocket.ABSENT,
                IdeSocket.NOT_A_SOCKET,
                IdeSocket.UNAVAILABLE -> rejected
            }
        }
    }
}

/** The facts an ended Host leaves: its marker, which Host progress names, and the IDE's socket record. */
private data class ExitedMarker(val host: MarkedHost, val socket: IdeSocketRecord)

private data class MarkedHost(val lock: Any, val pid: Long, val lifetime: String)

private data class IdeSocketRecord(val port: Any, val path: Path)

private fun exitedMarker(container: AdmittedContainer, profile: Path): Refinement<ExitedMarker, ContainerFailure> {
    if (!currentProfile(container)) return Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val host =
        when (val marked = markedHost(container, profile)) {
            is Refinement.Refined -> marked.value
            is Refinement.Rejected -> return marked
        }
    return when (val socket = ideSocketRecord(container.state)) {
        is Refinement.Refined -> Refinement.Refined(ExitedMarker(host, socket.value))
        is Refinement.Rejected -> socket
    }
}

private fun markedHost(container: AdmittedContainer, profile: Path): Refinement<MarkedHost, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val lock = profile.resolve(".lock")
    if (!protectedProfile(container.home, profile) || !protectedRecord(lock)) return rejected
    val key = retirementFileKey(lock) ?: return rejected
    val pid =
        when (val marked = markedProcess(lock)) {
            is Refinement.Refined -> marked.value
            is Refinement.Rejected -> return marked
        }
    val lifetime =
        when (val progress = progressLifetime(container.state, pid)) {
            is Refinement.Refined -> progress.value
            is Refinement.Rejected -> return progress
        }
    // A present PID, even with a different start time, cannot prove a PID-only marker stale.
    if (ProcessHandle.of(pid).isPresent || retirementFileKey(lock) != key) return rejected
    return Refinement.Refined(MarkedHost(key, pid, lifetime))
}

/** IntelliJ writes its PID in decimal with no line end. */
private fun markedProcess(lock: Path): Refinement<Long, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val text = Files.newInputStream(lock, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_PID_BYTES + 1) }.decodeToString()
    // At most ten digits, so the value fits a Long before the range check.
    if (!decimalPid.matches(text)) return rejected
    val pid = text.toLong()
    return if (pid <= Int.MAX_VALUE) Refinement.Refined(pid) else rejected
}

private fun progressLifetime(state: Path, pid: Long): Refinement<String, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val progress = state.resolve(HostProgressRecord.FILE_NAME)
    if (!privateRetirementRecord(progress)) return rejected
    val read = readContainerRecord<HostProgressRecord>(progress)
    if (read !is Refinement.Refined || read.value.schemaVersion != HostProgressRecord.SCHEMA_VERSION) return rejected
    return if (read.value.hostPid == pid) Refinement.Refined(read.value.hostLifetime) else rejected
}

private fun ideSocketRecord(state: Path): Refinement<IdeSocketRecord, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val port = state.resolve("system/.port")
    if (admitPrivateContainerDirectory(port.parent) !is Refinement.Refined || !protectedRecord(port)) return rejected
    val key = retirementFileKey(port) ?: return rejected
    val socket =
        when (val redirected = redirectedSocket(port)) {
            is Refinement.Refined -> redirected.value
            is Refinement.Rejected -> return redirected
        }
    return if (retirementFileKey(port) == key) Refinement.Refined(IdeSocketRecord(key, socket)) else rejected
}

/**
 * A Kast store path is too long for a Unix socket address, so IntelliJ writes the absolute path of a redirected socket
 * into `.port`, with no line end. A socket at `.port` itself is not admitted.
 */
private fun redirectedSocket(port: Path): Refinement<Path, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val bytes = Files.newInputStream(port, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_PORT_BYTES + 1) }
    if (bytes.size > MAXIMUM_PORT_BYTES) return rejected
    val text =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return rejected
        }
    if (text.isEmpty() || text.any { it.isISOControl() }) return rejected
    // The socket lives in the file system that holds the record.
    val socket = port.fileSystem.getPath(text)
    return if (socket.isAbsolute && socket.normalize() == socket) Refinement.Refined(socket) else rejected
}

/** The finite results of one non-blocking connection attempt to the IDE's socket. */
private enum class IdeSocket {
    REFUSED,
    ANSWERED,
    ABSENT,
    NOT_A_SOCKET,
    UNAVAILABLE,
}

/** Only a refusal shows that no process listens. A missing socket can mean an IDE that has not bound it yet. */
private fun probeIdeSocket(socket: Path): IdeSocket {
    if (Files.notExists(socket, NOFOLLOW_LINKS)) return IdeSocket.ABSENT
    return try {
        // A FIFO or device also refuses a Unix connection, so only the socket file type is admitted.
        val mode = Files.getAttribute(socket, "unix:mode", NOFOLLOW_LINKS) as? Int ?: return IdeSocket.UNAVAILABLE
        if (mode and FILE_TYPE_MASK != UNIX_SOCKET) return IdeSocket.NOT_A_SOCKET
        SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
            channel.configureBlocking(false)
            // A listener accepts or queues the attempt at once; neither waits for the IDE.
            channel.connect(UnixDomainSocketAddress.of(socket))
            IdeSocket.ANSWERED
        }
    } catch (_: ConnectException) {
        IdeSocket.REFUSED
    } catch (_: IOException) {
        IdeSocket.UNAVAILABLE
    } catch (_: UnsupportedOperationException) {
        // A file system without the unix attribute view cannot show the file type.
        IdeSocket.UNAVAILABLE
    }
}

private const val MAXIMUM_PORT_BYTES = 4096
private const val FILE_TYPE_MASK = 0xF000
private const val UNIX_SOCKET = 0xC000
private val decimalPid = Regex("[1-9][0-9]{0,9}")
