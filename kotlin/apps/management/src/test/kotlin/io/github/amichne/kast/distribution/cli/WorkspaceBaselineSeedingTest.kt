package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineJournal
import io.github.amichne.kast.distribution.contract.baseline.BaselineReceipt
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Which of a baseline restore and a new workspace wins, when both want this machine's saved index. */
class WorkspaceBaselineSeedingTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `no workspace is created while a baseline restore commits`() {
        val store =
            ContainerStore(
                temporary.toRealPath().resolve("manager"),
                (ContainerPlatform.current() as Refinement.Refined).value,
            )
        val runtime = containerRuntimeFixture(store)
        val workspace = Files.createDirectory(temporary.resolve("workspace"))
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create(name = "one", root = null, gradleHome = null, json = false),
                    workspace,
                ) as Refinement.Refined)
                .value
        val journal = store.root.resolve(BaselineJournal.PATH)
        val receipt = store.root.resolve(BaselineReceipt.PATH)
        val owner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        Files.createDirectories(journal.parent, owner)
        Files.createFile(journal)
        assertEquals(Refinement.Rejected(ContainerFailure.BASELINE_INCOMPLETE), store.create(creation, runtime))
        Files.delete(journal)
        // The complete commit falls between the choice of the seed and the publication.
        val overtaken =
            store.withStagedCreation(creation, runtime) { staged ->
                Files.createFile(receipt)
                store.publishCreation(staged)
            }
        assertEquals(Refinement.Rejected(ContainerFailure.BUSY), overtaken)
        Files.delete(receipt)
        // The commit began after the choice of the seed and has no receipt yet.
        val interrupted =
            store.withStagedCreation(creation, runtime) { staged ->
                Files.createFile(journal)
                store.publishCreation(staged)
            }
        assertEquals(Refinement.Rejected(ContainerFailure.BASELINE_INCOMPLETE), interrupted)
        Files.delete(journal)
        assertFalse(Files.exists(creation.directory))
        assertTrue(store.create(creation, runtime) is Refinement.Refined)
    }

    @Test
    fun `an import waits for a publication and then finds its workspace`() {
        val store =
            ContainerStore(
                temporary.toRealPath().resolve("manager"),
                (ContainerPlatform.current() as Refinement.Refined).value,
            )
        val runtime = containerRuntimeFixture(store)
        val workspace = Files.createDirectory(temporary.toRealPath().resolve("workspace"))
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create(name = "one", root = null, gradleHome = null, json = false),
                    workspace,
                ) as Refinement.Refined)
                .value
        fun seeding() = committedSeeding(store, workspace, "0".repeat(64))
        assertEquals(Refinement.Refined(BaselineSeeding.OPEN), seeding())
        val published =
            store.withStagedCreation(creation, runtime) { staged ->
                withContainerLock(store.root) {
                    assertEquals(Refinement.Rejected(ContainerFailure.BUSY), seeding())
                    store.publishCreation(staged)
                }
            }
        assertTrue(published is Refinement.Refined)
        assertEquals(Refinement.Refined(BaselineSeeding.WORKSPACE_EXISTS), seeding())
    }
}
