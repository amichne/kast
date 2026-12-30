package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.testFramework.LightVirtualFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class WorkspaceRefreshPlanCacheTest {
    private val key =
        WorkspaceRefreshPlanKey(
            rootModel = 3,
            vfsStructure = 11,
            linkedModules = setOf("/w", "/w/a"),
            lastImport = 100,
        )

    @Test
    fun `an unchanged key reuses the plan without planning again`() {
        val cache = WorkspaceRefreshPlanCache()
        val planned = Planner()
        val first = cache.plan(key, planned::plan)
        val second = cache.plan(key.copy(), planned::plan)
        assertEquals(1, planned.calls)
        assertSame(first.sessions, second.sessions)
        assertEquals(WorkspaceRefreshPlanning.COMPUTED, first.observation.planning)
        assertEquals(WorkspaceRefreshPlanning.REUSED, second.observation.planning)
        assertEquals(first.observation.copy(planning = WorkspaceRefreshPlanning.REUSED), second.observation)
    }

    @Test
    fun `each changed key part plans again`() {
        for (changed in
            listOf(
                key.copy(rootModel = 4),
                key.copy(vfsStructure = 12),
                key.copy(linkedModules = setOf("/w")),
                key.copy(linkedModules = null),
                key.copy(lastImport = 200),
                key.copy(lastImport = null),
            )) {
            val cache = WorkspaceRefreshPlanCache()
            val planned = Planner()
            val _ = cache.plan(key, planned::plan)
            val next = cache.plan(changed, planned::plan)
            assertEquals(2, planned.calls, "$changed")
            assertEquals(WorkspaceRefreshPlanning.COMPUTED, next.observation.planning)
        }
    }

    @Test
    fun `an invalid planned root plans again under the same key`() {
        val root = LightVirtualFile("a")
        val cache = WorkspaceRefreshPlanCache()
        val planned = Planner(listOf(RefreshSessionRoots(recursive = true, listOf(root))))
        val _ = cache.plan(key, planned::plan)
        root.isValid = false
        val next = cache.plan(key, planned::plan)
        assertEquals(2, planned.calls)
        assertEquals(WorkspaceRefreshPlanning.COMPUTED, next.observation.planning)
    }

    private class Planner(private val sessions: List<RefreshSessionRoots> = emptyList()) {
        var calls = 0

        fun plan(): WorkspaceRefreshPlan {
            calls++
            return WorkspaceRefreshPlan(
                sessions = sessions,
                libraries = LibraryFiles.NONE,
                outsideInputs = emptyList(),
                observation =
                    WorkspaceRefreshScopeObservation(
                        scope = WorkspaceRefreshScopeKind.IMPORTED,
                        recursiveRoots = 2,
                        flatDirectories = 1,
                        outsideLibraries = 0,
                        planning = WorkspaceRefreshPlanning.COMPUTED,
                    ),
            )
        }
    }
}
