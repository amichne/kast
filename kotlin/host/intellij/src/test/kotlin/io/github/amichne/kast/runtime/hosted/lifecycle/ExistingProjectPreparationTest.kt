package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeProjectOwnership
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ExistingProjectPreparationTest {
    @Test
    fun `only a managed project without a Gradle link retries its first link`() {
        val retried =
            IdeProjectOwnership.entries
                .flatMap { ownership -> GradleLinkObservation.entries.map { ownership to it } }
                .filter { (ownership, link) ->
                    existingProjectPreparation(ownership, link) == ExistingProjectPreparation.INITIAL_LINK
                }
        assertEquals(listOf(IdeProjectOwnership.MANAGED to GradleLinkObservation.UNLINKED), retried)
    }

    @Test
    fun `a managed project reopened as borrowed keeps its managed ownership`() {
        val state = IdeLifecycleState(UUID.randomUUID())
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/worktree")) as Refinement.Refined).value
        val managed = UUID.randomUUID()
        val opened = state.observeOwned(managed, root, IdeProjectOwnership.MANAGED)
        assertEquals(
            ObservedLifecycleProject(opened.target, IdeProjectOwnership.MANAGED),
            state.observeOwned(managed, root, IdeProjectOwnership.BORROWED),
        )
        assertEquals(
            IdeProjectOwnership.BORROWED,
            state.observeOwned(UUID.randomUUID(), root, IdeProjectOwnership.BORROWED).ownership,
        )
    }
}
