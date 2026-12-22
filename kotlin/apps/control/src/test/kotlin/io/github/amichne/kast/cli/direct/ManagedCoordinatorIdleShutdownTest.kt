package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import java.nio.file.Path
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The idle shutdown decides only when a Host stops itself, so a changed value never rejects a request. */
class ManagedCoordinatorIdleShutdownTest {
    private val root = canonicalRootFixture(Path.of("/workspaces/a"))
    private val inherited = WorkspaceSettings.explicit(emptyMap())

    private fun idle(setting: String) = WorkspaceSettings.explicit(mapOf("KAST_HOST_IDLE_SHUTDOWN" to setting))

    @Test
    fun `reads continue on the running Host after the idle shutdown is set, changed or removed`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(emptyMap(), workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(root, inherited, prepareRead)))

            assertEquals("a#1", host(operations.execute(root, idle("5"), prepareRead)))
            assertEquals("a#1", host(operations.execute(root, idle("off"), prepareRead)))
            assertEquals("existing", host(operations.execute(root, idle("5"), retainedRead)))
            assertEquals("a#1", host(operations.execute(root, inherited, prepareRead)))
            assertEquals(listOf(root), workspaces.preparations.toList())
        }
    }

    @Test
    fun `the next Host starts with the changed idle shutdown`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(emptyMap(), workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(root, inherited, prepareRead)))
            assertEquals(WorkspaceDrain.DRAINED, operations.drain(root))

            assertEquals("a#2", host(operations.execute(root, idle("5"), prepareRead)))
            assertEquals(listOf("", "5"), workspaces.launchedIdleShutdowns.toList())
        }
    }

    @Test
    fun `a caller with another idle shutdown joins a running preparation`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(root)
        ManagedCoordinatorOperations(emptyMap(), workspaces).use { operations ->
            val first = async(Dispatchers.Default) { operations.execute(root, inherited, prepareRead) }
            workspaces.awaitPreparationStart()
            // An undispatched start reaches the preparation before the release below.
            val joined = async(start = CoroutineStart.UNDISPATCHED) { operations.execute(root, idle("5"), prepareRead) }
            workspaces.releasePreparation(root)

            assertEquals("a#1", host(first.await()))
            assertEquals("a#1", host(joined.await()))
            assertEquals(listOf(root), workspaces.preparations.toList())
        }
    }
}
