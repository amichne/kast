package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import java.nio.file.Path
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagedCoordinatorGradleHomeTest {
    private val root = canonicalRootFixture(Path.of("/workspaces/a"))

    @Test
    fun `a caller that states a Gradle home joins a preparation that states none`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(root)
        ManagedCoordinatorOperations(emptyMap(), workspaces).use { operations ->
            val defaults = WorkspaceSettings.explicit(emptyMap())
            val first = async(Dispatchers.Default) { operations.execute(root, defaults, prepareRead) }
            workspaces.awaitPreparationStart()
            val stated = WorkspaceSettings.explicit(mapOf("GRADLE_USER_HOME" to "/gradle"))
            // An undispatched start reaches the preparation before the release below.
            val joined = async(start = CoroutineStart.UNDISPATCHED) { operations.execute(root, stated, prepareRead) }
            workspaces.releasePreparation(root)

            // Only workspace admission knows the recorded home, so the coordinator compares no Gradle homes itself.
            assertEquals("a#1", host(first.await()))
            assertEquals("a#1", host(joined.await()))
            assertEquals(listOf(root), workspaces.preparations.toList())
            assertEquals(
                setOf(emptyMap(), mapOf("GRADLE_USER_HOME" to "/gradle")),
                workspaces.leasedGradleHomes.toSet(),
            )
        }
    }

    @Test
    fun `a caller never receives the Gradle home rejection of the preparation that it joined`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(root)
        workspaces.unrecordedGradleHomes += "/other"
        ManagedCoordinatorOperations(emptyMap(), workspaces).use { operations ->
            val wrong = WorkspaceSettings.explicit(mapOf("GRADLE_USER_HOME" to "/other"))
            val first = async(Dispatchers.Default) { operations.execute(root, wrong, prepareRead) }
            workspaces.awaitPreparationStart()
            val omitted = WorkspaceSettings.explicit(emptyMap())
            val joined = async(start = CoroutineStart.UNDISPATCHED) { operations.execute(root, omitted, prepareRead) }
            workspaces.releasePreparation(root)

            assertEquals(rejectedOperation(unrecordedGradleHome(root, "/other")), first.await())
            assertEquals("a#1", host(joined.await()))
            assertEquals(listOf(root, root), workspaces.preparations.toList())
        }
    }
}
