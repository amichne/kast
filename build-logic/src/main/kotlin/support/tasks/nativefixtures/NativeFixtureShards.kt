package support.tasks.nativefixtures

import java.io.File
import org.gradle.api.tasks.testing.TestFilter

/**
 * Stable shards of one native fixture suite, so that each shard runs in its own IDE process and directory.
 *
 * Every shard but the last includes the test classes assigned to it by source file name. The last shard excludes
 * all of those classes, so a class that no file name predicts (a second class in a file, or a file added after the
 * configuration was stored) still runs in exactly one shard.
 */
class NativeFixtureShards private constructor(private val assigned: List<List<String>>) {
    /** The number of shards. */
    val count: Int
        get() = assigned.size + 1

    /** Applies shard [index], counted from 0, to [filter]. */
    fun select(index: Int, filter: TestFilter) {
        require(index in 0 until count) { "Shard $index is outside 0 until $count" }
        if (index < assigned.size) {
            assigned[index].forEach { filter.includeTestsMatching(pattern(it)) }
        } else {
            assigned.flatten().forEach { filter.excludeTestsMatching(pattern(it)) }
        }
    }

    companion object {
        private const val SUFFIX = "Test.kt"

        /** Splits the test classes under [sourceRoot] into [count] shards in sorted, round-robin order. */
        fun of(sourceRoot: File, count: Int): NativeFixtureShards {
            val names =
                sourceRoot
                    .walkTopDown()
                    .filter { it.isFile && it.name.endsWith(SUFFIX) }
                    .map { it.name.removeSuffix(".kt") }
                    .distinct()
                    .sorted()
                    .toList()
            return of(names, count)
        }

        internal fun of(classNames: List<String>, count: Int): NativeFixtureShards {
            require(count >= 1) { "A suite needs at least one shard" }
            val assigned = List(count - 1) { shard -> classNames.filterIndexed { i, _ -> i % count == shard } }
            return NativeFixtureShards(assigned)
        }

        private fun pattern(simpleName: String) = "*.$simpleName"
    }
}
