package io.github.amichne.kast.distribution.cli

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.file.Path

/** The UTF-8 allocator changed names in JDK 22. Arena allocation leaves the trailing NUL zero-filled. */
internal fun Arena.allocatePath(path: Path): MemorySegment {
    val bytes = path.toString().encodeToByteArray()
    return allocate(bytes.size + 1L).copyFrom(MemorySegment.ofArray(bytes))
}
