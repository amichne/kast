package io.github.amichne.kast.distribution.cli

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/**
 * The slots of one snapshot base key under [root]: the shared slot, named by the base key, and one slot per Git
 * repository. Repositories do not evict each other; at most [MAXIMUM_REPOSITORY_SLOTS] repository slots are kept. Every
 * function reads the file system, so callers run it inside [containerFiles].
 */
internal class WorkspaceSeedSnapshotSlots(private val root: Path) {
    /** The shared slot of [base] and each of its repository slots that exist, in name order. */
    fun of(base: String): List<String> {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return emptyList()
        return Files.newDirectoryStream(root).use { entries ->
            entries
                .map { it.fileName.toString() }
                .filter { it == base || it.startsWith(base + REPOSITORY_SLOT) }
                .filter { Files.isDirectory(root.resolve(it), NOFOLLOW_LINKS) }
                .sorted()
        }
    }

    /** The last capture or seed of [slot]: the time of its use marker, or of its record before any seed. */
    fun lastUse(slot: String): FileTime {
        val marker = root.resolve(slot).resolve(USE_MARKER)
        return Files.getLastModifiedTime(
            if (Files.exists(marker, NOFOLLOW_LINKS)) marker else recordOf(slot),
            NOFOLLOW_LINKS,
        )
    }

    /**
     * The complete slots of [base], best first: the slot whose donor is the recipient itself, then by the work the
     * donor saves [recipient], then by the most recent use and the slot name. [read] yields null for an incomplete
     * slot.
     */
    fun ranked(
        base: String,
        recipientId: String,
        recipient: WorkspaceSeedIdentity,
        read: (String) -> WorkspaceSeedSnapshotRecord?,
    ): List<RankedSnapshotSlot> =
        of(base)
            .mapNotNull { slot ->
                read(slot)?.let { record ->
                    val affinity =
                        if (record.donor == recipientId) WorkspaceSeedAffinity.SAME_WORKSPACE
                        else recipient.affinity(record.identity(root.fileSystem))
                    RankedSnapshotSlot(slot, affinity, lastUse(slot), record)
                }
            }
            .sortedWith(
                compareBy<RankedSnapshotSlot> { it.affinity.ordinal }
                    .thenByDescending {
                        it.affinity == WorkspaceSeedAffinity.SAME_WORKSPACE && it.record.project != null
                    }
                    .thenByDescending { it.used }
                    .thenBy { it.key }
            )

    /** The repository slots of [base] to remove so that at most [MAXIMUM_REPOSITORY_SLOTS] remain with [kept]. */
    fun evictable(base: String, kept: String): List<String> {
        val others = of(base).filter { it != base && it != kept }.sortedBy(::lastUse)
        return others.take(maxOf(0, others.size + 1 - MAXIMUM_REPOSITORY_SLOTS))
    }

    private fun recordOf(slot: String): Path = root.resolve(slot).resolve(SNAPSHOT_RECORD)

    companion object {
        const val SNAPSHOT_RECORD = "seed.json"

        const val MAXIMUM_REPOSITORY_SLOTS = 3

        /** Recreated by each seed, so the file system stamps the slot's last use and no clock is read. */
        const val USE_MARKER = "used"

        /** Separates a repository slot from its base key, so that no leftover prefix of the base matches it. */
        private const val REPOSITORY_SLOT = ".repository-"

        private const val REPOSITORY_DIGEST_CHARACTERS = 16

        /** The slot of one Git repository under [base]: a digest of its common directory. */
        fun repositorySlot(base: String, repository: GitCommonDirectory): String =
            named(base, repository.path.toString())

        /** The slot of one workspace outside Git under [base], after another index took the shared slot. */
        fun donorSlot(base: String, donor: String): String = named(base, donor)

        private fun named(base: String, owner: String): String =
            base + REPOSITORY_SLOT + sha256Text(owner).take(REPOSITORY_DIGEST_CHARACTERS)
    }
}

/** A complete slot with the work its donor saves a recipient and the time of its last use. */
internal class RankedSnapshotSlot(
    val key: String,
    override val affinity: WorkspaceSeedAffinity,
    val used: FileTime,
    val record: WorkspaceSeedSnapshotRecord,
) : RankedWorkspaceSeed
