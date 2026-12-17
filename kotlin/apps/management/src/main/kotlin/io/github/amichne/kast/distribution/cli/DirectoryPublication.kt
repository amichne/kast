package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.file.Path

internal enum class DirectoryPublication {
    PUBLISHED,
    TARGET_EXISTS,
    UNSUPPORTED,
    IO_FAILURE,
}

/** Both native calls refuse replacement even if another writer creates an empty directory after staging. */
internal fun publishDirectoryNoReplace(staged: Path, destination: Path): DirectoryPublication {
    val platform =
        when (val current = ContainerPlatform.current()) {
            is Refinement.Refined -> current.value
            is Refinement.Rejected -> return DirectoryPublication.UNSUPPORTED
        }
    val operation =
        when (platform) {
            ContainerPlatform.MACOS_ARM64,
            ContainerPlatform.MACOS_X64 -> ExclusiveRename.DARWIN
            ContainerPlatform.LINUX_ARM64,
            ContainerPlatform.LINUX_X64 -> ExclusiveRename.LINUX
        }
    val linker = Linker.nativeLinker()
    val function = linker.defaultLookup().find(operation.symbol)
    if (function.isEmpty) return DirectoryPublication.UNSUPPORTED
    val capture = Linker.Option.captureCallState("errno")
    val rename = linker.downcallHandle(function.get(), operation.descriptor, capture)
    return Arena.ofConfined().use { arena ->
        val state = arena.allocate(Linker.Option.captureStateLayout())
        val source = arena.allocateFrom(staged.toString())
        val target = arena.allocateFrom(destination.toString())
        val result =
            when (operation) {
                ExclusiveRename.DARWIN -> rename.invokeWithArguments(state, source, target, RENAME_EXCL)
                ExclusiveRename.LINUX ->
                    rename.invokeWithArguments(state, AT_FDCWD, source, AT_FDCWD, target, RENAME_NOREPLACE)
            }
                as Int
        if (result == 0) DirectoryPublication.PUBLISHED else operation.failure(errno(state))
    }
}

private enum class ExclusiveRename(val symbol: String, val descriptor: FunctionDescriptor) {
    DARWIN("renamex_np", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT)),
    LINUX("renameat2", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT)),
}

// Linux reports EINVAL for flags the filesystem cannot implement. Never retry with plain rename.
private fun ExclusiveRename.failure(error: Errno): DirectoryPublication =
    when {
        error.code == EEXIST -> DirectoryPublication.TARGET_EXISTS
        this == ExclusiveRename.LINUX && error.code in setOf(EINVAL, LINUX_ENOSYS, LINUX_EOPNOTSUPP) ->
            DirectoryPublication.UNSUPPORTED
        this == ExclusiveRename.DARWIN && error.code == DARWIN_ENOTSUP -> DirectoryPublication.UNSUPPORTED
        else -> DirectoryPublication.IO_FAILURE
    }

private const val EEXIST = 17
private const val RENAME_EXCL = 4
private const val AT_FDCWD = -100
private const val RENAME_NOREPLACE = 1
private const val LINUX_ENOSYS = 38
