package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SessionPreparationTrustTest {
    @Test
    fun `a linked worktree maps its root into the checkout that git records in both directions`(
        @TempDir temporary: Path
    ) {
        val (checkout, worktree) = linkedWorktree(temporary.toRealPath(), relative = false)
        Files.createDirectories(checkout.resolve("build-logic"))
        Files.createDirectories(worktree.resolve("build-logic"))
        assertEquals(checkout, linkedWorktreeCheckoutRoot(worktree))
        assertEquals(checkout.resolve("build-logic"), linkedWorktreeCheckoutRoot(worktree.resolve("build-logic")))
    }

    @Test
    fun `relative git pointers resolve from the files that hold them`(@TempDir temporary: Path) {
        val (checkout, worktree) = linkedWorktree(temporary.toRealPath(), relative = true)
        assertEquals(checkout, linkedWorktreeCheckoutRoot(worktree))
    }

    @Test
    fun `a checkout, a forged link and a root missing from the checkout map to nothing`(@TempDir temporary: Path) {
        val root = temporary.toRealPath()
        val (checkout, worktree) = linkedWorktree(root, relative = false)
        assertNull(linkedWorktreeCheckoutRoot(checkout))
        Files.createDirectories(worktree.resolve("only-here"))
        assertNull(linkedWorktreeCheckoutRoot(worktree.resolve("only-here")))
        // A directory can claim a checkout's worktree, but that checkout names its real worktree back.
        val forged = Files.createDirectory(root.resolve("forged"))
        Files.writeString(forged.resolve(".git"), "gitdir: ${checkout.resolve(".git/worktrees/feature")}\n")
        assertNull(linkedWorktreeCheckoutRoot(forged))
        Files.writeString(worktree.resolve(".git"), "gitdir: ${checkout.resolve(".git")}\n")
        assertNull(linkedWorktreeCheckoutRoot(worktree))
    }

    @Test
    fun `only a recorded workspace or a worktree of one is trusted`(@TempDir temporary: Path) {
        val root = temporary.toRealPath()
        val store = ContainerStore(root.resolve("store"), (ContainerPlatform.current() as Refinement.Refined).value)
        val (checkout, worktree) = linkedWorktree(root, relative = false)
        val unrelated = Files.createDirectory(root.resolve("unrelated"))
        val runtime = containerRuntimeFixture(store)
        assertEquals(SessionPreparationTrust.UNTRUSTED, sessionPreparationTrust(store, checkout))
        assertEquals(SessionPreparationTrust.UNTRUSTED, sessionPreparationTrust(store, worktree))
        record(store, runtime, "checkout", checkout)
        assertEquals(SessionPreparationTrust.TRUSTED_WORKSPACE, sessionPreparationTrust(store, checkout))
        assertEquals(SessionPreparationTrust.TRUSTED_WORKTREE, sessionPreparationTrust(store, worktree))
        assertEquals(SessionPreparationTrust.UNTRUSTED, sessionPreparationTrust(store, unrelated))
        record(store, runtime, "worktree", worktree)
        assertEquals(SessionPreparationTrust.TRUSTED_WORKSPACE, sessionPreparationTrust(store, worktree))
    }
}

/** The files `git worktree add ../feature` writes, with absolute or `worktree.useRelativePaths` pointers. */
private fun linkedWorktree(root: Path, relative: Boolean): Pair<Path, Path> {
    val checkout = Files.createDirectory(root.resolve("main"))
    val worktree = Files.createDirectory(root.resolve("feature"))
    val administration = Files.createDirectories(checkout.resolve(".git/worktrees/feature"))
    Files.writeString(administration.resolve("commondir"), "../..\n")
    Files.writeString(
        administration.resolve("gitdir"),
        if (relative) "../../../../feature/.git\n" else "${worktree.resolve(".git")}\n",
    )
    Files.writeString(
        worktree.resolve(".git"),
        "gitdir: ${if (relative) "../main/.git/worktrees/feature" else administration.toString()}\n",
    )
    return checkout to worktree
}

private fun record(store: ContainerStore, runtime: AdmittedContainerRuntime, name: String, workspace: Path) {
    val creation =
        (store.admitCreation(
                ContainerCommand.Create(name, null, null, false),
                workspace,
                WorkspaceDependencySharing.SHARED,
            ) as Refinement.Refined)
            .value
    val _ = store.create(creation, runtime) as Refinement.Refined
}
