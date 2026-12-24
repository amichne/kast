package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.core.CanonicalWorkspaceDirectory
import io.github.amichne.kast.kernel.Refinement
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.*

internal data class WorkspaceRegistration(val root: CanonicalWorkspaceDirectory) {
    val id: CoordinatorWorkspaceId = CoordinatorWorkspaceId.derive(root)
}

@kotlinx.serialization.Serializable
enum class EnrollmentFailure {
    PATH_REJECTED,
    DOCUMENT_REJECTED,
    WRITE_REJECTED,
    WORKSPACE_CONFLICT,
    CAPACITY_EXCEEDED,
}

@JvmInline
internal value class WorkspaceRegistryRevision private constructor(val value: Long) {
    internal fun next(): Refinement<WorkspaceRegistryRevision, EnrollmentFailure> =
        if (value == Long.MAX_VALUE) Refinement.Rejected(EnrollmentFailure.CAPACITY_EXCEEDED)
        else Refinement.Refined(WorkspaceRegistryRevision(value + 1))

    companion object {
        val Empty = WorkspaceRegistryRevision(0)

        internal fun admit(raw: Long): WorkspaceRegistryRevision? =
            raw.takeIf { it >= 0 }?.let(::WorkspaceRegistryRevision)
    }
}

internal data class WorkspaceRegistrationAcknowledgement(
    val workspace: WorkspaceRegistration,
    val revision: WorkspaceRegistryRevision,
)

internal data class WorkspaceRegistrySnapshot(
    val revision: WorkspaceRegistryRevision,
    val workspaces: List<WorkspaceRegistration>,
)

internal sealed interface WorkspaceRegistryRead {
    data class Read(val snapshot: WorkspaceRegistrySnapshot) : WorkspaceRegistryRead

    data class Rejected(val failure: EnrollmentFailure) : WorkspaceRegistryRead
}

/** Bounded desired workspace registrations, independent of runtime readiness or frontend lifetime. */
internal class WorkspaceEnrollmentStore(private val file: Path) {
    internal fun snapshot(): WorkspaceRegistryRead =
        try {
            var parent = file.parent ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.PATH_REJECTED)
            while (true) {
                try {
                    val attributes =
                        Files.readAttributes(
                            parent,
                            java.nio.file.attribute.BasicFileAttributes::class.java,
                            LinkOption.NOFOLLOW_LINKS,
                        )
                    if (!attributes.isDirectory || parent.toRealPath() != parent)
                        return WorkspaceRegistryRead.Rejected(EnrollmentFailure.PATH_REJECTED)
                    break
                } catch (_: java.nio.file.NoSuchFileException) {
                    parent = parent.parent ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.PATH_REJECTED)
                }
            }
            when {
                !file.isAbsolute || file.normalize() != file || Files.isSymbolicLink(file) ->
                    WorkspaceRegistryRead.Rejected(EnrollmentFailure.PATH_REJECTED)
                !Files.exists(file, LinkOption.NOFOLLOW_LINKS) ->
                    WorkspaceRegistryRead.Read(WorkspaceRegistrySnapshot(WorkspaceRegistryRevision.Empty, emptyList()))
                !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAXIMUM_BYTES ->
                    WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
                else -> {
                    val bytes =
                        Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use {
                            it.readNBytes(MAXIMUM_BYTES.toInt() + 1)
                        }
                    if (file.parent.toRealPath() != file.parent)
                        WorkspaceRegistryRead.Rejected(EnrollmentFailure.PATH_REJECTED)
                    else if (bytes.size > MAXIMUM_BYTES)
                        WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
                    else decode(Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject)
                }
            }
        } catch (_: Exception) {
            WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
        }

    private fun decode(doc: JsonObject): WorkspaceRegistryRead {
        if (doc.keys != setOf("schemaVersion", "revision", "roots") || doc["schemaVersion"] != JsonPrimitive(2)) {
            return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
        }
        val revision =
            (doc["revision"] as? JsonPrimitive)?.longOrNull
                ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
        val roots =
            doc["roots"] as? JsonArray ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
        if (revision < 1 || roots.isEmpty() || roots.size > MAXIMUM_WORKSPACES)
            return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
        val workspaces = roots.map { raw ->
            val text =
                (raw as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
                    ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
            val root =
                CanonicalWorkspaceDirectory.admit(Path.of(text))
                    ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.PATH_REJECTED)
            WorkspaceRegistration(root)
        }
        if (workspaces.map { it.id }.toSet().size != workspaces.size)
            return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED)
        return WorkspaceRegistryRead.Read(
            WorkspaceRegistrySnapshot(
                WorkspaceRegistryRevision.admit(revision)
                    ?: return WorkspaceRegistryRead.Rejected(EnrollmentFailure.DOCUMENT_REJECTED),
                workspaces,
            )
        )
    }

    fun enroll(root: Path): Refinement<WorkspaceRegistrationAcknowledgement, EnrollmentFailure> {
        val canonical =
            try {
                root.takeIf(Path::isAbsolute)?.toRealPath()?.let(CanonicalWorkspaceDirectory::admit)
            } catch (_: Exception) {
                null
            } ?: return Refinement.Rejected(EnrollmentFailure.PATH_REJECTED)
        return enroll(canonical)
    }

    internal fun enroll(
        canonical: CanonicalWorkspaceDirectory
    ): Refinement<WorkspaceRegistrationAcknowledgement, EnrollmentFailure> {
        if (CanonicalWorkspaceDirectory.admit(canonical.path) != canonical)
            return Refinement.Rejected(EnrollmentFailure.PATH_REJECTED)
        return synchronized(locks.computeIfAbsent(file) { Any() }) {
            try {
                if (!file.isAbsolute || file.normalize() != file)
                    return@synchronized Refinement.Rejected(EnrollmentFailure.PATH_REJECTED)
                Files.createDirectories(file.parent)
                if (file.parent.toRealPath() != file.parent || Files.isSymbolicLink(file))
                    return@synchronized Refinement.Rejected(EnrollmentFailure.PATH_REJECTED)
                Files.setPosixFilePermissions(file.parent, PosixFilePermissions.fromString("rwx------"))
                val lockPath = file.resolveSibling("${file.fileName}.lock")
                FileChannel.open(
                        lockPath,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                    .use { channel ->
                        Files.setPosixFilePermissions(lockPath, PosixFilePermissions.fromString("rw-------"))
                        val lock =
                            channel.tryLock()
                                ?: return@synchronized Refinement.Rejected(EnrollmentFailure.WRITE_REJECTED)
                        lock.use { enrollLocked(canonical) }
                    }
            } catch (_: Exception) {
                Refinement.Rejected(EnrollmentFailure.WRITE_REJECTED)
            }
        }
    }

    private fun enrollLocked(
        canonical: CanonicalWorkspaceDirectory
    ): Refinement<WorkspaceRegistrationAcknowledgement, EnrollmentFailure> {
        val previous =
            when (val read = snapshot()) {
                is WorkspaceRegistryRead.Read -> read.snapshot
                is WorkspaceRegistryRead.Rejected -> return Refinement.Rejected(read.failure)
            }
        val registration = WorkspaceRegistration(canonical)
        if (previous.workspaces.any { it.root == canonical })
            return Refinement.Refined(WorkspaceRegistrationAcknowledgement(registration, previous.revision))
        if (previous.workspaces.size >= MAXIMUM_WORKSPACES)
            return Refinement.Rejected(EnrollmentFailure.CAPACITY_EXCEEDED)
        val revision =
            when (val next = previous.revision.next()) {
                is Refinement.Refined -> next.value
                is Refinement.Rejected -> return Refinement.Rejected(next.failure)
            }
        val document = encodeWorkspaceRegistry(WorkspaceRegistrySnapshot(revision, previous.workspaces + registration))
        if (document.toByteArray().size > MAXIMUM_BYTES) return Refinement.Rejected(EnrollmentFailure.CAPACITY_EXCEEDED)
        val temporary = Files.createTempFile(file.parent, ".enrollment-", ".json")
        try {
            Files.writeString(temporary, document)
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return Refinement.Refined(WorkspaceRegistrationAcknowledgement(registration, revision))
    }

    private companion object {
        const val MAXIMUM_WORKSPACES = CoordinatorOperationalLimits.maximumWorkspaces
        val MAXIMUM_BYTES = CoordinatorOperationalLimits.maximumRegistryBytes.toLong()
        val locks = ConcurrentHashMap<Path, Any>()
    }
}
