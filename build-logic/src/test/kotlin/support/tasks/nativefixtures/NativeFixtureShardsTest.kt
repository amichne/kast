package support.tasks.nativefixtures

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.gradle.api.tasks.testing.TestFilter
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeFixtureShardsTest {
    @TempDir lateinit var root: Path

    @Test
    fun `every class runs in exactly one shard and the last shard excludes the assigned classes`() {
        val shards = NativeFixtureShards.of(listOf("ATest", "BTest", "CTest", "DTest", "ETest"), 3)
        val filters = (0 until shards.count).map { index -> filter(shards, index) }

        assertEquals(3, shards.count)
        assertEquals(setOf("*.ATest", "*.DTest"), filters[0].includePatterns)
        assertEquals(setOf("*.BTest", "*.ETest"), filters[1].includePatterns)
        assertEquals(emptySet<String>(), filters[2].includePatterns)
        assertEquals(setOf("*.ATest", "*.BTest", "*.DTest", "*.ETest"), filters[2].excludePatterns)
        assertEquals(emptySet<String>(), filters[0].excludePatterns + filters[1].excludePatterns)
    }

    @Test
    fun `one shard selects the whole suite`() {
        val shards = NativeFixtureShards.of(listOf("ATest"), 1)
        val filter = filter(shards, 0)

        assertEquals(1, shards.count)
        assertEquals(emptySet<String>(), filter.includePatterns + filter.excludePatterns)
    }

    @Test
    fun `source files are read in sorted order and only test files are assigned`() {
        root.resolve("a/b").createDirectories()
        root.resolve("a/b/ZTest.kt").writeText("")
        root.resolve("a/ATest.kt").writeText("")
        root.resolve("a/Support.kt").writeText("")
        val shards = NativeFixtureShards.of(root.toFile(), 2)
        val filter = filter(shards, 0)

        assertEquals(setOf("*.ATest"), filter.includePatterns)
    }

    @Test
    fun `a shard outside the suite is rejected`() {
        val shards = NativeFixtureShards.of(listOf("ATest"), 2)

        assertThrows(IllegalArgumentException::class.java) { shards.select(2, filter(shards, 0)) }
    }

    private fun filter(shards: NativeFixtureShards, index: Int): TestFilter {
        val project = ProjectBuilder.builder().withProjectDir(root.resolve("project-$index").toFile()).build()
        val task = project.tasks.register("shard$index", org.gradle.api.tasks.testing.Test::class.java).get()
        shards.select(index, task.filter)
        return task.filter
    }
}
