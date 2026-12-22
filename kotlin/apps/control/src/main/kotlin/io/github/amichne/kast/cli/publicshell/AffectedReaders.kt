package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.ReadLimitParameter
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * How many reads of one affected command overlap. Each read answers one file, declaration or name and depends on no
 * other read of its step, so the overlap changes the time of a report and nothing in it.
 */
internal enum class AffectedReaders(private val count: Int) {
    ONE(1),

    /** The Host's default reader capacity: more reads would only wait there and spend their own deadlines. */
    HOST_CAPACITY(ReadLimitParameter.HOST_READERS.defaultValue);

    /**
     * What [read] answers for each item, in the order of [items]. The first failure in that order is thrown as it is.
     * No read is still running when this returns or throws, so an interrupted caller leaves no read behind.
     */
    fun <Item, Answer> each(items: List<Item>, read: (Item) -> Answer): List<Answer> {
        val executor = Executors.newFixedThreadPool(count, Thread.ofVirtual().name("kast-affected-read-", 0).factory())
        try {
            return items.map { item -> executor.submit(Callable { read(item) }) }.map { it.get() }
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            executor.shutdownNow()
            executor.close()
        }
    }
}
