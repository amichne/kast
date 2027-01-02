package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitReason
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.SPARSE
import java.nio.file.StandardOpenOption.WRITE
import kotlin.time.Duration
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceSeedSnapshotTest {
    @Test
    fun `a workspace created while its donor runs seeds from the donor's last stop`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        Files.writeString(donor.state.resolve("system/index/library-index"), "stopped")
        assertEquals(
            WorkspaceSeedResult.Seeded(donor.id.text, WorkspaceSeedTransfer.Cloned, WorkspaceSeedAffinity.COMPATIBLE),
            seedResult(create(store, temporary, "first", runtime)),
        )
        markRunning(donor)
        Files.writeString(donor.state.resolve("system/index/library-index"), "running")
        val second = create(store, temporary, "second", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(
                donor.id.text,
                WorkspaceSeedTransfer.Cloned,
                WorkspaceSeedAffinity.COMPATIBLE,
            ),
            seedResult(second),
        )
        assertEquals("stopped", Files.readString(second.state.resolve("system/index/library-index")))
        assertFalse(Files.exists(HostExitRecord.path(second.state)))
    }

    @Test
    fun `a stopped Host saves its storage before restarting only when its endpoint is gone`(@TempDir temporary: Path) {
        // Creation never proves a stopped donor here, so a seed can come only from the snapshot.
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        Files.writeString(donor.state.resolve("system/index/library-index"), "restarted")
        prepare(donor, runtime, WorkspaceSeedEndpoint.UNPROVEN)
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(create(store, temporary, "unproven", runtime)))
        prepare(donor, runtime, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val restarted = create(store, temporary, "restarted", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(
                donor.id.text,
                WorkspaceSeedTransfer.Cloned,
                WorkspaceSeedAffinity.COMPATIBLE,
            ),
            seedResult(restarted),
        )
        assertEquals("restarted", Files.readString(restarted.state.resolve("system/index/library-index")))
    }

    @Test
    fun `a Host lifetime is saved once and an incomplete snapshot is never read`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        val snapshots = WorkspaceSeedSnapshots(store)
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copyIndex))
        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, snapshots.capture(donor, ::copyIndex))
        recordExit(donor, "223e4567-e89b-12d3-a456-426614174000")
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copyIndex))
        val snapshot =
            store.root.resolve("shared/seeds").resolve(WorkspaceSeedSnapshots.snapshotKey(runtime, donor.gradleHome))
        Files.delete(snapshot.resolve("seed.json"))
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(create(store, temporary, "incomplete", runtime)))
    }

    @Test
    fun `a Host start lists the checkout only when its last stop is not saved yet`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val listed = mutableListOf<Path>()
        val digest = BuildInputDigest("digest")
        val snapshots =
            WorkspaceSeedSnapshots(
                store,
                buildInputs = { checkout ->
                    listed.add(checkout)
                    digest
                },
            )
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copyIndex))
        assertEquals(listOf(donor.workspace), listed)
        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, snapshots.capture(donor, ::copyIndex))
        assertEquals(listOf(donor.workspace), listed)
    }

    @Test
    fun `a refused clone saves a private index copy for a worktree while the donor runs`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        val system = donor.state.resolve("system")
        val file = Files.writeString(system.resolve("index/library-index"), "stopped")
        Files.writeString(system.resolve("caches/records.dat"), "records")
        for (name in WORKSPACE_PROJECT_STORAGE) Files.createDirectory(system.resolve(name))
        val snapshots = WorkspaceSeedSnapshots(store)
        val outcome =
            snapshots.capture(donor) { _, target ->
                Files.writeString(target.resolve("partial"), "incomplete")
                WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
            }
        assertEquals(WorkspaceSeedSnapshotOutcome.Copied(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED), outcome)
        markRunning(donor)
        Files.writeString(file, "live")
        val recipient = create(store, temporary, "second", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(
                donor.id.text,
                WorkspaceSeedTransfer.Cloned,
                WorkspaceSeedAffinity.COMPATIBLE,
            ),
            seedResult(recipient),
        )
        val snapshot = snapshotSystem(store, donor)
        assertEquals(
            WORKSPACE_SEED_STORAGE.sorted(),
            Files.list(snapshot).use { it.map { path -> path.fileName.toString() }.sorted().toList() },
        )
        assertFalse(Files.isSameFile(file, snapshot.resolve("index/library-index")))
        assertEquals("stopped", Files.readString(recipient.state.resolve("system/index/library-index")))
        assertEquals("records", Files.readString(recipient.state.resolve("system/caches/records.dat")))
        assertFalse(Files.exists(HostExitRecord.path(recipient.state)))
    }

    @Test
    fun `a missing cache tree allows a replacement even for the same lifetime`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val snapshots = WorkspaceSeedSnapshots(store)
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copyIndex))
        Files.delete(snapshotSystem(store, donor).resolve("caches"))
        assertFalse(snapshots.holds(donor))
        val cause = WorkspaceSeedCloneUnsupported.REFLINK_REFUSED
        assertEquals(
            WorkspaceSeedSnapshotOutcome.Copied(cause),
            snapshots.capture(donor) { _, _ -> WorkspaceSeedClone.Unsupported(cause) },
        )
        assertTrue(snapshots.holds(donor))
    }

    @Test
    fun `snapshot copy progress reports only the result and the clone refusal`() {
        val cause = WorkspaceSeedCloneUnsupported.REFLINK_REFUSED
        for ((outcome, name) in
            listOf(
                WorkspaceSeedSnapshotOutcome.Copied(cause) to "COPIED",
                WorkspaceSeedSnapshotOutcome.Compacted(cause) to "COMPACTED",
                WorkspaceSeedSnapshotOutcome.CopyLimit(cause) to "COPY_LIMIT",
            )) {
            val encoded = containerJson.encodeToString<WorkspaceSeedSnapshotOutcome>(outcome)
            val payload = containerJson.parseToJsonElement(encoded).jsonObject
            assertEquals(setOf("type", "cause"), payload.keys)
            assertEquals(name, payload.getValue("type").jsonPrimitive.content)
            assertEquals("REFLINK_REFUSED", payload.getValue("cause").jsonPrimitive.content)
        }
    }

    @Test
    fun `a second stop on a filesystem without clones keeps the existing copy`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val file = Files.writeString(donor.state.resolve("system/index/library-index"), "first")
        val refused = WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
        val snapshots = WorkspaceSeedSnapshots(store)
        val _ = snapshots.capture(donor) { _, _ -> refused }
        recordExit(donor, "223e4567-e89b-12d3-a456-426614174000")
        Files.writeString(file, "second")
        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, snapshots.capture(donor) { _, _ -> refused })
        assertEquals("first", Files.readString(snapshotSystem(store, donor).resolve("index/library-index")))
    }

    @Test
    fun `snapshot copy leaves room for a recipient and discards the refused clone`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        Files.writeString(donor.state.resolve("system/index/library-index"), "1234")
        Files.writeString(donor.state.resolve("system/caches/records.dat"), "5678")
        val cause = WorkspaceSeedCloneUnsupported.REFLINK_REFUSED
        fun capture(space: Long) =
            WorkspaceSeedSnapshots(store) { space }
                .capture(donor) { _, target ->
                    Files.writeString(target.resolve("partial"), "incomplete")
                    WorkspaceSeedClone.Unsupported(cause)
                }
        assertEquals(WorkspaceSeedSnapshotOutcome.CopyLimit(cause), capture(15))
        assertFalse(Files.list(store.root.resolve("shared/seeds")).use { it.anyMatch(Files::isDirectory) })
        assertEquals(WorkspaceSeedSnapshotOutcome.Copied(cause), capture(16))
    }

    @Test
    fun `an oversized content store cannot be omitted without detaching its records`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val system = donor.state.resolve("system")
        Files.writeString(system.resolve("index/library-index"), "abcd")
        Files.writeString(system.resolve("caches/records.dat"), "1234")
        Files.writeString(system.resolve("caches/content.dat"), "content")
        // The index and records fit, but there is no name table with which to clear the content references.
        val snapshots = WorkspaceSeedSnapshots(store) { 16L }
        val result =
            snapshots.capture(donor) { _, _ ->
                WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
            }

        assertEquals(WorkspaceSeedSnapshotOutcome.CaptureFailed, result)
        assertFalse(snapshots.holds(donor))
        assertFalse(Files.list(store.root.resolve("shared/seeds")).use { it.anyMatch(Files::isDirectory) })
        assertEquals("1234", Files.readString(system.resolve("caches/records.dat")))
        assertEquals("content", Files.readString(system.resolve("caches/content.dat")))
    }

    @Test
    fun `a snapshot over one GiB is skipped even with ample disk space`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val file = donor.state.resolve("system/index/library-index")
        FileChannel.open(file, CREATE_NEW, WRITE, SPARSE).use { it.write(ByteBuffer.wrap(byteArrayOf(1)), 1L shl 30) }
        val cause = WorkspaceSeedCloneUnsupported.REFLINK_REFUSED
        val snapshots = WorkspaceSeedSnapshots(store) { Long.MAX_VALUE }
        assertEquals(
            WorkspaceSeedSnapshotOutcome.CopyLimit(cause),
            snapshots.capture(donor) { _, _ -> WorkspaceSeedClone.Unsupported(cause) },
        )
        assertFalse(Files.list(store.root.resolve("shared/seeds")).use { it.anyMatch(Files::isDirectory) })
    }

    @Test
    fun `failed clones and unadmitted copy sources leave no staged snapshot`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val snapshots = WorkspaceSeedSnapshots(store)
        assertEquals(
            WorkspaceSeedSnapshotOutcome.CaptureFailed,
            snapshots.capture(donor) { _, _ -> WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE) },
        )
        val protected = Files.writeString(temporary.resolve("outside"), "protected")
        Files.createSymbolicLink(donor.state.resolve("system/index/linked"), protected)
        assertEquals(
            WorkspaceSeedSnapshotOutcome.CaptureFailed,
            snapshots.capture(donor) { _, _ -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.PLATFORM) },
        )
        assertFalse(Files.list(store.root.resolve("shared/seeds")).use { it.anyMatch(Files::isDirectory) })
        assertEquals("protected", Files.readString(protected))
    }

    @Test
    fun `a private workspace and another IDE distribution share no snapshot`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create("private", null, null, false),
                    Files.createDirectory(temporary.resolve("private")).toRealPath(),
                    WorkspaceDependencySharing.PRIVATE,
                ) as Refinement.Refined)
                .value
        val private = (store.create(creation, runtime) as Refinement.Refined).value
        recordExit(private, LIFETIME)
        assertEquals(
            WorkspaceSeedSnapshotOutcome.NotShared,
            WorkspaceSeedSnapshots(store).capture(private, ::copyIndex),
        )
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, WorkspaceSeedSnapshots(store).capture(donor, ::copyIndex))
        val other = containerRuntimeFixture(store, "other Host", distribution = "b".repeat(64))
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(create(store, temporary, "other", other)))
    }

    @Test
    fun `a vanished workspace whose index can seed nothing is reclaimed`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create("private", null, null, false),
                    Files.createDirectory(temporary.resolve("private")).toRealPath(),
                    WorkspaceDependencySharing.PRIVATE,
                ) as Refinement.Refined)
                .value
        val private = (store.create(creation, runtime) as Refinement.Refined).value
        val unsettled = create(store, temporary, "unsettled", runtime)
        val other =
            create(
                store,
                temporary,
                "other",
                containerRuntimeFixture(store, "other Host", distribution = "b".repeat(64)),
            )
        for (container in listOf(private, unsettled, other)) {
            if (container != unsettled) recordExit(container, LIFETIME)
            assertEquals(Refinement.Refined(Unit), store.recordRetirement(container))
            Files.delete(container.workspace)
        }
        reclaimVanishedWorkspaces(store, runtime)
        for (container in listOf(private, unsettled, other)) assertFalse(Files.exists(container.directory))
    }
}

/** A vanished workspace offers its settled index to the snapshot once, then leaves the store. */
class WorkspaceSeedVanishedTest {
    @Test
    fun `a copied settled index reaches the snapshot before its missing workspace is reclaimed`(
        @TempDir temporary: Path
    ) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        // A container image or CI cache carries this container to a machine without its workspace path.
        val copied = create(store, temporary, "copied", runtime)
        recordExit(copied, LIFETIME)
        Files.writeString(copied.state.resolve("system/index/library-index"), "copied")
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(copied))
        Files.delete(copied.workspace)
        reclaimVanishedWorkspaces(store, runtime)
        assertFalse(Files.exists(copied.directory))
        val recipient = create(store, temporary, "recipient", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(
                copied.id.text,
                WorkspaceSeedTransfer.Cloned,
                WorkspaceSeedAffinity.COMPATIBLE,
            ),
            seedResult(recipient),
        )
        assertEquals("copied", Files.readString(recipient.state.resolve("system/index/library-index")))
    }

    @Test
    fun `a removed worktree is reclaimed when the snapshot keeps another workspace's prepared model`(
        @TempDir temporary: Path
    ) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        val worktree = create(store, temporary, "worktree", runtime)
        val checkout = Path.of("/checkout")
        val prepared =
            WorkspaceSeedSnapshotRecord(
                ContainerId.forWorkspace(checkout).text,
                LIFETIME,
                IndexProject(checkout.toString(), "a".repeat(64)),
            )
        val key = WorkspaceSeedSnapshots.snapshotKey(runtime, worktree.gradleHome)
        val installed =
            WorkspaceSeedSnapshots(store).install(key, prepared) { system ->
                for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(system.resolve(storage))
                Files.writeString(system.resolve("index/library-index"), "imported")
                Refinement.Refined(Unit)
            }
        assertEquals(WorkspaceSeedSnapshotInstall.Installed, installed)
        recordExit(worktree, "223e4567-e89b-12d3-a456-426614174000")
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(worktree))
        Files.delete(worktree.workspace)
        reclaimVanishedWorkspaces(store, runtime)
        // The snapshot declined the worktree's index, so keeping the container would serve no later workspace.
        assertFalse(Files.exists(worktree.directory))
        assertEquals("imported", Files.readString(snapshotSystem(store, worktree).resolve("index/library-index")))
    }

    @Test
    fun `a removed worktree whose Host still holds its lock is kept until the Host stops`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        val worktree = create(store, temporary, "worktree", runtime)
        recordExit(worktree, LIFETIME)
        Files.writeString(worktree.state.resolve("system/index/library-index"), "worktree")
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(worktree))
        markRunning(worktree)
        Files.delete(worktree.workspace)
        reclaimVanishedWorkspaces(store, runtime)
        assertTrue(Files.isDirectory(worktree.directory))
        Files.delete(ideLock(worktree))
        reclaimVanishedWorkspaces(store, runtime)
        assertFalse(Files.exists(worktree.directory))
        assertEquals("worktree", Files.readString(snapshotSystem(store, worktree).resolve("index/library-index")))
    }
}

/** When a capture refreshes the saved snapshot, by the donor model's Gradle cache JARs. */
class WorkspaceSeedSnapshotRefreshTest {
    @Test
    fun `a filesystem without clones copies again only after the donor imports other Gradle JARs`(
        @TempDir temporary: Path
    ) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        val table = donor.state.resolve(projectFixture(donor).keys.single { it.endsWith("/libraries.xml") })
        fun dependsOn(version: String) {
            val jar = donor.gradleHome.resolve("caches/modules-2/files-2.1/lib-$version.jar")
            Files.writeString(
                table,
                """<component name="libraryTable"><library name="lib"><CLASSES>""" +
                    """<root url="jar://$jar!/" /></CLASSES></library></component>""",
            )
        }
        val index = donor.state.resolve("system/index/library-index")
        val refused = WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
        val snapshots = WorkspaceSeedSnapshots(store)
        fun stop(lifetime: String, content: String): WorkspaceSeedSnapshotOutcome {
            recordExit(donor, lifetime)
            Files.writeString(index, content)
            return snapshots.capture(donor) { _, _ -> refused }
        }
        dependsOn("1.0")
        assertEquals(WorkspaceSeedSnapshotOutcome.Copied(refused.cause), stop(LIFETIME, "first"))
        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, stop("223e4567-e89b-12d3-a456-426614174000", "second"))
        assertEquals("first", Files.readString(snapshotSystem(store, donor).resolve("index/library-index")))
        dependsOn("2.0")
        assertEquals(
            WorkspaceSeedSnapshotOutcome.Copied(refused.cause),
            stop("323e4567-e89b-12d3-a456-426614174000", "third"),
        )
        assertEquals("third", Files.readString(snapshotSystem(store, donor).resolve("index/library-index")))
    }

    @Test
    fun `a capture keeps a prepared model unless its own workspace changed Gradle JARs`() {
        val project = IndexProject("/checkout", "model")
        val first = LibraryRoots("first")
        val second = LibraryRoots("second")
        fun record(donor: String, lifetime: String, libraries: LibraryRoots?, project: IndexProject? = null) =
            WorkspaceSeedSnapshotRecord(donor, lifetime, project, libraries = libraries)
        fun donor(name: String, lifetime: String, libraries: LibraryRoots?) =
            SnapshotDonor(name, lifetime) { libraries }
        val cases =
            listOf(
                Triple(null, donor("a", "1", null), SnapshotCapture.REPLACE),
                Triple(record("a", "1", first), donor("a", "1", second), SnapshotCapture.KEEP),
                Triple(record("a", "1", first), donor("a", "2", first), SnapshotCapture.CLONE),
                Triple(record("a", "1", first), donor("b", "2", null), SnapshotCapture.CLONE),
                Triple(record("a", "1", first), donor("b", "2", second), SnapshotCapture.REPLACE),
                Triple(record("a", "1", null), donor("a", "2", first), SnapshotCapture.REPLACE),
                Triple(record("a", "1", first, project), donor("a", "2", second), SnapshotCapture.REPLACE),
                Triple(record("a", "1", first, project), donor("a", "2", first), SnapshotCapture.KEEP),
                Triple(record("a", "1", first, project), donor("b", "2", second), SnapshotCapture.KEEP),
                Triple(record("a", "1", null, project), donor("a", "2", second), SnapshotCapture.KEEP),
            )
        for ((saved, source, expected) in cases) assertEquals(
            expected,
            snapshotCapture(saved, source),
            "$saved -> ${source.donor} ${source.hostLifetime}",
        )
    }

    @Test
    fun `a decision that keeps the snapshot never reads the donor model or its checkout`() {
        val project = IndexProject("/checkout", "model")
        val first = LibraryRoots("first")
        val unread = { error("the donor was read") }
        val kept =
            listOf(
                WorkspaceSeedSnapshotRecord("a", "1", libraries = first),
                WorkspaceSeedSnapshotRecord("b", "1", project, libraries = first),
                WorkspaceSeedSnapshotRecord("a", "0", project),
            )
        for (saved in kept) assertEquals(
            SnapshotCapture.KEEP,
            snapshotCapture(
                saved,
                SnapshotDonor(donor = "a", hostLifetime = "1", buildInputs = unread, libraries = unread),
            ),
        )
    }

    @Test
    fun `a snapshot record names its library roots only when they are known`() {
        fun keys(record: WorkspaceSeedSnapshotRecord) =
            containerJson.parseToJsonElement(containerJson.encodeToString(record)).jsonObject
        val known = keys(WorkspaceSeedSnapshotRecord("donor", LIFETIME, libraries = LibraryRoots("abc")))
        assertEquals(setOf("donor", "hostLifetime", "schemaVersion", "libraries"), known.keys)
        assertEquals("abc", known.getValue("libraries").jsonPrimitive.content)
        val unknown = WorkspaceSeedSnapshotRecord("donor", LIFETIME)
        assertEquals(setOf("donor", "hostLifetime", "schemaVersion"), keys(unknown).keys)
        // A record saved before this field existed has exactly these keys and still reads.
        assertEquals(
            unknown,
            containerJson.decodeFromString<WorkspaceSeedSnapshotRecord>(containerJson.encodeToString(unknown)),
        )
    }
}

private const val LIFETIME = "123e4567-e89b-12d3-a456-426614174000"

private fun snapshotSystem(store: ContainerStore, donor: AdmittedContainer): Path =
    store.root
        .resolve("shared/seeds")
        .resolve(WorkspaceSeedSnapshots.snapshotKey(donor.runtime, donor.gradleHome))
        .resolve("system")

private fun snapshotStore(temporary: Path, endpoint: WorkspaceSeedEndpoint): ContainerStore =
    ContainerStore(
        temporary.toRealPath().resolve("store"),
        (ContainerPlatform.current() as Refinement.Refined).value,
        { _, _, _ -> endpoint },
        ::copyStorage,
    )

/** A snapshot holds index storage only. */
private fun copyIndex(source: Path, destination: Path): WorkspaceSeedClone =
    copyStorage(source, destination, WorkspaceSeedScope.INDEX)

/** Stands in for a filesystem clone with a real copy, so the recipient's bytes prove where its storage came from. */
private fun copyStorage(source: Path, destination: Path, scope: WorkspaceSeedScope): WorkspaceSeedClone {
    val storage =
        when (scope) {
            WorkspaceSeedScope.INDEX -> WORKSPACE_SEED_STORAGE
            WorkspaceSeedScope.WORKSPACE ->
                WORKSPACE_SEED_STORAGE + WORKSPACE_PROJECT_STORAGE.filter { Files.isDirectory(source.resolve(it)) }
        }
    val paths = storage.flatMap { directory -> Files.walk(source.resolve(directory)).use { it.toList() } }
    for (path in paths) {
        val target = destination.resolve(source.relativize(path))
        if (Files.isDirectory(path)) Files.createDirectories(target) else Files.copy(path, target)
    }
    return WorkspaceSeedClone.Completed
}

private fun create(
    store: ContainerStore,
    temporary: Path,
    name: String,
    runtime: AdmittedContainerRuntime,
): AdmittedContainer {
    val workspace = Files.createDirectory(temporary.resolve(name)).toRealPath()
    val creation =
        (store.admitCreation(
                ContainerCommand.Create(name, null, null, false),
                workspace,
                WorkspaceDependencySharing.SHARED,
            ) as Refinement.Refined)
            .value
    return (store.create(creation, runtime) as Refinement.Refined).value
}

private fun recordExit(container: AdmittedContainer, lifetime: String) {
    for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(container.state.resolve("system/$storage"))
    Files.deleteIfExists(HostExitRecord.path(container.state))
    writeContainerRecord(
        HostExitRecord.path(container.state),
        HostExitRecord(HostExitReason.SETTLED, HostExitIndexState.SMART, lifetime),
    )
}

/** A running IDE holds its configuration lock. */
private fun markRunning(container: AdmittedContainer) {
    Files.writeString(ideLock(container), "running")
}

private fun ideLock(container: AdmittedContainer): Path {
    val launch = SelectedIdeInstallation.resolve(container.runtime.home) as SelectedIdeLaunch.Resolved
    val plugins = SelectedIdeInstallation.pluginRoot(launch, container.home) as Refinement.Refined
    return plugins.value.value.parent.resolve(".lock")
}

private fun prepare(container: AdmittedContainer, runtime: AdmittedContainerRuntime, endpoint: WorkspaceSeedEndpoint) {
    (ContainerQueryLease.acquire(container) as Refinement.Refined).value.use { lease ->
        val prepared =
            // The copy stands in for clonefile, so the capture also runs where APFS is absent.
            prepareContainerGeneration(
                lease,
                runtime,
                ElapsedTimeAllowance.Unlimited,
                Uncontended,
                { _, _, _ -> endpoint },
                ::copyStorage,
            )
        assertEquals(container.home, (prepared as Refinement.Refined).value.home)
    }
}

private object Uncontended : ContainerPreparationWait {
    override fun elapsed(): Duration = Duration.ZERO

    override fun pause(duration: Duration): Unit = error("unexpected lock contention")

    override fun admitActive(): Refinement<Unit, ContainerFailure> = Refinement.Refined(Unit)
}
