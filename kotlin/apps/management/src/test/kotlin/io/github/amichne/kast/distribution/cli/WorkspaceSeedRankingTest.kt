package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceSeedRankingTest {
    @Test
    fun `a donor with the same build files outranks a newer donor of another build`(@TempDir temporary: Path) {
        val store =
            ContainerStore(
                temporary.toRealPath().resolve("store"),
                platform(),
                WorkspaceSeedHostProbe { _, _, _ -> WorkspaceSeedEndpoint.HOST_UNAVAILABLE },
                { _, _, _ -> WorkspaceSeedClone.Completed },
            )
        val runtime = containerRuntimeFixture(store)
        val gradle = Files.createDirectory(temporary.resolve("gradle")).toRealPath()
        fun donor(name: String, build: String, modified: Long): AdmittedContainer =
            (store.create(creation(store, temporary, name, gradle, WorkspaceDependencySharing.PRIVATE), runtime)
                    as Refinement.Refined)
                .value
                .also {
                    Files.writeString(it.workspace.resolve("build.gradle.kts"), build)
                    replaceExit(it, exitRecord())
                    Files.setLastModifiedTime(HostExitRecord.path(it.state), FileTime.fromMillis(modified))
                }
        val same = donor("same", "plugins { java }", 1000)
        val _ = donor("other", "plugins { application }", 2000)
        val workspace = Files.createDirectory(temporary.resolve("recipient")).toRealPath()
        Files.writeString(workspace.resolve("build.gradle.kts"), "plugins { java }")
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create("recipient", null, gradle.toString(), false),
                    workspace,
                    WorkspaceDependencySharing.SHARED,
                ) as Refinement.Refined)
                .value
        val recipient = (store.create(creation, runtime) as Refinement.Refined).value

        assertEquals(
            WorkspaceSeedResult.Seeded(
                same.id.text,
                WorkspaceSeedTransfer.Cloned,
                WorkspaceSeedAffinity.SAME_BUILD_INPUTS,
            ),
            seedResult(recipient),
        )
    }

    @Test
    fun `build files decide the digest and build output does not`(@TempDir temporary: Path) {
        val first = Files.createDirectories(temporary.resolve("first/app"))
        val second = Files.createDirectories(temporary.resolve("second/app"))
        for (root in listOf(first.parent, second.parent)) {
            Files.writeString(root.resolve("settings.gradle.kts"), "include(\"app\")")
            Files.writeString(root.resolve("app/build.gradle.kts"), "plugins { java }")
            Files.createDirectories(root.resolve("gradle"))
            Files.writeString(root.resolve("gradle/libs.versions.toml"), "[versions]\nkotlin = \"1\"")
        }
        Files.createDirectories(second.parent.resolve("app/build"))
        Files.writeString(second.parent.resolve("app/build/build.gradle.kts"), "generated")
        Files.writeString(second.parent.resolve("README.md"), "not a build input")
        assertEquals(buildInputDigest(first.parent), buildInputDigest(second.parent))

        Files.writeString(second.parent.resolve("gradle/libs.versions.toml"), "[versions]\nkotlin = \"2\"")
        assertNotEquals(buildInputDigest(first.parent), buildInputDigest(second.parent))
        assertNull(buildInputDigest(Files.createDirectory(temporary.resolve("empty"))))
    }

    @Test
    fun `a Host start lists the checkout only when its last stop is not saved yet`(@TempDir temporary: Path) {
        val store = ContainerStore(temporary.toRealPath().resolve("store"), platform())
        val request =
            creation(
                store = store,
                temporary = temporary,
                name = "donor",
                gradle = null,
                sharing = WorkspaceDependencySharing.SHARED,
            )
        val donor = (store.create(request, containerRuntimeFixture(store)) as Refinement.Refined).value
        replaceExit(donor, exitRecord())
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
        val clone = { _: Path, target: Path ->
            for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(target.resolve(storage))
            WorkspaceSeedClone.Completed
        }
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, clone))
        assertEquals(listOf(donor.workspace), listed)
        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, snapshots.capture(donor, clone))
        assertEquals(listOf(donor.workspace), listed)
    }

    @Test
    fun `a linked worktree shares the common directory of its main checkout`(@TempDir temporary: Path) {
        val main = Files.createDirectories(temporary.resolve("main/.git/worktrees/feature")).parent.parent.parent
        val worktree = Files.createDirectory(temporary.resolve("feature"))
        val administration = main.resolve(".git/worktrees/feature")
        Files.writeString(worktree.resolve(".git"), "gitdir: $administration\n")
        Files.writeString(administration.resolve("commondir"), "../..\n")
        val other = Files.createDirectories(temporary.resolve("other/.git")).parent

        assertEquals(gitCommonDirectory(main), gitCommonDirectory(worktree))
        assertEquals(gitCommonDirectory(main), gitCommonDirectory(Files.createDirectory(worktree.resolve("module"))))
        assertNotEquals(gitCommonDirectory(main), gitCommonDirectory(other))
        assertEquals(
            WorkspaceSeedAffinity.SAME_REPOSITORY,
            WorkspaceSeedIdentity.of(main).affinity(WorkspaceSeedIdentity.of(worktree)),
        )
        assertEquals(
            WorkspaceSeedAffinity.COMPATIBLE,
            WorkspaceSeedIdentity.of(main).affinity(WorkspaceSeedIdentity.of(other)),
        )
    }
}
