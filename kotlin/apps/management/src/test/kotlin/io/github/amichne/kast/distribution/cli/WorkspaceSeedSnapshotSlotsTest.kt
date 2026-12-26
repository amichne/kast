package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceSeedSnapshotSlotsTest {
    @Test
    fun `each repository keeps its own snapshot and a recipient seeds from its own repository`(
        @TempDir temporary: Path
    ) {
        val root = temporary.toRealPath()
        // Creation never proves a stopped donor here, so a seed can come only from the snapshot.
        val store =
            ContainerStore(root.resolve("store"), platform(), { _, _, _ -> WorkspaceSeedEndpoint.UNPROVEN }, ::copyTree)
        val runtime = containerRuntimeFixture(store)
        val snapshots = WorkspaceSeedSnapshots(store)
        fun captured(repository: String): AdmittedContainer =
            container(store, checkout(root, repository, "donor"), runtime).also {
                replaceExit(it, exitRecord())
                Files.writeString(it.state.resolve("system/index/library-index"), repository)
                val outcome =
                    snapshots.capture(it) { source, target -> copyTree(source, target, WorkspaceSeedScope.INDEX) }
                assertEquals(WorkspaceSeedSnapshotOutcome.Captured, outcome)
            }
        val _ = captured("first")
        val second = captured("second")
        val base = WorkspaceSeedSnapshots.snapshotKey(second.runtime, second.gradleHome)
        assertEquals(2, WorkspaceSeedSnapshotSlots(root.resolve("store/shared/seeds")).of(base).size)

        val recipient = container(store, checkout(root, "second", "recipient"), runtime)

        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(
                second.id.text,
                WorkspaceSeedTransfer.Cloned,
                WorkspaceSeedAffinity.SAME_REPOSITORY,
            ),
            seedResult(recipient),
        )
        assertEquals("second", Files.readString(recipient.state.resolve("system/index/library-index")))
    }

    @Test
    fun `a capture that publishes no new slot evicts no repository slot`(@TempDir temporary: Path) {
        val root = temporary.toRealPath()
        val store =
            ContainerStore(root.resolve("store"), platform(), { _, _, _ -> WorkspaceSeedEndpoint.UNPROVEN }, ::copyTree)
        val runtime = containerRuntimeFixture(store)
        fun capture(repository: String, snapshots: WorkspaceSeedSnapshots, clone: (Path, Path) -> WorkspaceSeedClone) =
            container(store, checkout(root, repository, "donor"), runtime).let {
                replaceExit(it, exitRecord())
                Files.writeString(it.state.resolve("system/index/library-index"), repository)
                it to snapshots.capture(it, clone)
            }
        val copy = { source: Path, target: Path -> copyTree(source, target, WorkspaceSeedScope.INDEX) }
        for (repository in listOf("first", "second", "third")) {
            val _ = capture(repository, WorkspaceSeedSnapshots(store), copy)
        }
        // No clone and no room for a byte copy: the fourth repository's capture publishes nothing.
        val (donor, outcome) =
            capture("fourth", WorkspaceSeedSnapshots(store) { 0L }) { _, _ ->
                WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
            }

        assertEquals(
            WorkspaceSeedSnapshotOutcome.CopyLimit(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED),
            outcome,
        )
        val base = WorkspaceSeedSnapshots.snapshotKey(donor.runtime, donor.gradleHome)
        assertEquals(3, WorkspaceSeedSnapshotSlots(root.resolve("store/shared/seeds")).of(base).size)
    }

    @Test
    fun `a slot left by a contended eviction goes at the next capture`(@TempDir temporary: Path) {
        val root = temporary.toRealPath()
        val store =
            ContainerStore(root.resolve("store"), platform(), { _, _, _ -> WorkspaceSeedEndpoint.UNPROVEN }, ::copyTree)
        val runtime = containerRuntimeFixture(store)
        val snapshots = WorkspaceSeedSnapshots(store)
        val seeds = root.resolve("store/shared/seeds")
        fun capture(donor: AdmittedContainer) =
            snapshots.capture(donor) { source, target -> copyTree(source, target, WorkspaceSeedScope.INDEX) }
        val donors =
            listOf("first", "second", "third", "fourth").map {
                container(store, checkout(root, it, "donor"), runtime).also { donor ->
                    replaceExit(donor, exitRecord())
                }
            }
        donors.take(3).forEach { assertEquals(WorkspaceSeedSnapshotOutcome.Captured, capture(it)) }
        val base = WorkspaceSeedSnapshots.snapshotKey(donors[0].runtime, donors[0].gradleHome)
        val oldest = WorkspaceSeedSnapshotSlots.repositorySlot(base, gitCommonDirectory(donors[0].workspace)!!)
        // A seed holds the oldest slot's lock, so the fourth capture cannot evict it.
        FileChannel.open(seeds.resolve("$oldest.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { assertEquals(WorkspaceSeedSnapshotOutcome.Captured, capture(donors[3])) }
        }
        assertEquals(4, WorkspaceSeedSnapshotSlots(seeds).of(base).size)

        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, capture(donors[1]))

        assertEquals(3, WorkspaceSeedSnapshotSlots(seeds).of(base).size)
        assertFalse(Files.exists(seeds.resolve(oldest)))
    }

    @Test
    fun `a repository capture retires the shared model only when its own workspace changed Gradle JARs`() {
        val project = IndexProject("/checkout", "model")
        val first = LibraryRoots("first")
        val model = WorkspaceSeedSnapshotRecord("a", "1", project, libraries = first)
        fun donor(name: String, libraries: LibraryRoots?) = SnapshotDonor(name, "2") { libraries }

        assertTrue(modelSuperseded(model, donor("a", LibraryRoots("second"))))
        assertFalse(modelSuperseded(model, donor("a", first)))
        assertFalse(modelSuperseded(model, donor("a", null)))
        assertFalse(modelSuperseded(model, donor("b", LibraryRoots("second"))))
        assertFalse(modelSuperseded(model.copy(project = null), donor("a", LibraryRoots("second"))))
        assertFalse(modelSuperseded(null, donor("a", LibraryRoots("second"))))
    }

    @Test
    fun `the slots of a base key are its shared slot and its repository slots`(@TempDir root: Path) {
        val repository = slot(root, repositorySlot("first"), record("a"), used = 0)
        val _ = slot(root, BASE, record("b"), used = 0)
        Files.createDirectory(root.resolve(".staging-$BASE-1"))
        Files.createDirectory(root.resolve("${BASE}ment"))
        Files.writeString(root.resolve("$BASE.lock"), "")

        assertEquals(listOf(BASE, repository).sorted(), WorkspaceSeedSnapshotSlots(root).of(BASE))
    }

    @Test
    fun `the recipient's own slot ranks first, then the work each donor saves`(@TempDir root: Path) {
        val repository = GitCommonDirectory(root.resolve("first/.git"))
        val sameRepository = slot(root, repositorySlot("first"), record("a", repository = repository), used = 3000)
        val sameBuild = slot(root, repositorySlot("second"), record("b", buildInputs = "digest"), used = 1000)
        val _ = slot(root, repositorySlot("third"), record("c"), used = 4000)
        val _ = slot(root, BASE, record(RECIPIENT), used = 0)
        val incomplete = slot(root, repositorySlot("fourth"), record("d", repository = repository), used = 5000)
        val slots = WorkspaceSeedSnapshotSlots(root)

        val ranked =
            slots.ranked(BASE, RECIPIENT, WorkspaceSeedIdentity(repository, BuildInputDigest("digest"))) { slot ->
                if (slot == incomplete) null else readRecord(root, slot)
            }

        assertEquals(
            listOf(
                BASE to WorkspaceSeedAffinity.SAME_WORKSPACE,
                sameBuild to WorkspaceSeedAffinity.SAME_BUILD_INPUTS,
                sameRepository to WorkspaceSeedAffinity.SAME_REPOSITORY,
                repositorySlot("third") to WorkspaceSeedAffinity.COMPATIBLE,
            ),
            ranked.map { it.key to it.affinity },
        )
    }

    @Test
    fun `a new repository slot evicts the least recently used ones beyond the limit`(@TempDir root: Path) {
        val used = (1..5).map { slot(root, repositorySlot("repository-$it"), record("d$it"), used = it * 1000L) }
        val _ = slot(root, BASE, record("shared"), used = 0)
        val slots = WorkspaceSeedSnapshotSlots(root)

        assertEquals(used.take(2), slots.evictable(BASE, used[4]))
        Files.createFile(root.resolve(used[0]).resolve(WorkspaceSeedSnapshotSlots.USE_MARKER))
        assertEquals(listOf(used[1], used[2]), slots.evictable(BASE, used[4]))
        assertEquals(emptyList<String>(), slots.evictable(BASE, repositorySlot("absent")).drop(3))
    }
}

private const val BASE = "base"
private const val RECIPIENT = "recipient"

private fun repositorySlot(name: String): String =
    WorkspaceSeedSnapshotSlots.repositorySlot(BASE, GitCommonDirectory(Path.of("/repositories", name, ".git")))

private fun record(
    donor: String,
    repository: GitCommonDirectory? = null,
    buildInputs: String? = null,
): WorkspaceSeedSnapshotRecord =
    WorkspaceSeedSnapshotRecord(donor, LIFETIME, repository = repository?.path?.toString(), buildInputs = buildInputs)

private fun slot(root: Path, name: String, record: WorkspaceSeedSnapshotRecord, used: Long): String {
    val path = Files.createDirectory(root.resolve(name)).resolve(WorkspaceSeedSnapshotSlots.SNAPSHOT_RECORD)
    writeContainerRecord(path, record)
    Files.setLastModifiedTime(path, FileTime.fromMillis(used))
    return name
}

private fun readRecord(root: Path, slot: String): WorkspaceSeedSnapshotRecord =
    (readContainerRecord<WorkspaceSeedSnapshotRecord>(
            root.resolve(slot).resolve(WorkspaceSeedSnapshotSlots.SNAPSHOT_RECORD)
        )
            as Refinement.Refined)
        .value

/** A checkout inside the Git repository [repository] under [root]. */
private fun checkout(root: Path, repository: String, name: String): Path {
    Files.createDirectories(root.resolve("$repository/.git"))
    return Files.createDirectory(root.resolve("$repository/$name")).toRealPath()
}

private fun container(store: ContainerStore, workspace: Path, runtime: AdmittedContainerRuntime): AdmittedContainer {
    val name = "${workspace.parent.fileName}-${workspace.fileName}"
    val creation =
        (store.admitCreation(
                ContainerCommand.Create(name, null, null, false),
                workspace,
                WorkspaceDependencySharing.SHARED,
            ) as Refinement.Refined)
            .value
    return (store.create(creation, runtime) as Refinement.Refined).value
}

/** Stands in for a filesystem clone with a real copy, so the recipient's bytes prove where its storage came from. */
private fun copyTree(source: Path, destination: Path, scope: WorkspaceSeedScope): WorkspaceSeedClone {
    val storage =
        when (scope) {
            WorkspaceSeedScope.INDEX -> WORKSPACE_SEED_STORAGE
            WorkspaceSeedScope.WORKSPACE ->
                WORKSPACE_SEED_STORAGE + WORKSPACE_PROJECT_STORAGE.filter { Files.isDirectory(source.resolve(it)) }
        }
    for (path in storage.flatMap { directory -> Files.walk(source.resolve(directory)).use { it.toList() } }) {
        val target = destination.resolve(source.relativize(path))
        if (Files.isDirectory(path)) Files.createDirectories(target) else Files.copy(path, target)
    }
    return WorkspaceSeedClone.Completed
}

private const val LIFETIME = "123e4567-e89b-12d3-a456-426614174000"
