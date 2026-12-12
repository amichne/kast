package io.github.amichne.kast.distribution.cli

import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT

/** The C `errno` that one native call left. */
@JvmInline internal value class Errno(val code: Int)

internal fun errno(state: MemorySegment): Errno =
    Errno(state.get(JAVA_INT, Linker.Option.captureStateLayout().byteOffset(groupElement("errno"))))

// Shared by file cloning and directory publication on the supported Linux and Darwin architectures.
internal const val EINVAL = 22
internal const val DARWIN_ENOTSUP = 45
internal const val LINUX_EOPNOTSUPP = 95
