package io.github.amichne.kast.runtime.hosted.lifecycle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagedIgnoredDependencyTreesTest {
    @Test
    fun `adds each dependency tree after the existing entries`() {
        assertEquals(
            "*.pyc;.git;__pycache__;node_modules;.venv;",
            withIgnoredDependencyTrees("*.pyc;.git;__pycache__;"),
        )
    }

    @Test
    fun `keeps a list that already ignores every dependency tree unchanged`() {
        val current = ".venv;.git;node_modules"
        assertEquals(current, withIgnoredDependencyTrees(current))
    }

    @Test
    fun `adds only the missing tree`() {
        assertEquals(".git;node_modules;.venv;", withIgnoredDependencyTrees(".git;node_modules;"))
    }

    @Test
    fun `an empty list gains both trees`() {
        assertEquals("node_modules;.venv;", withIgnoredDependencyTrees(""))
    }

    @Test
    fun `a pattern that only contains a tree name does not count as that tree`() {
        assertEquals("node_modules_cache;node_modules;.venv;", withIgnoredDependencyTrees("node_modules_cache"))
    }
}
