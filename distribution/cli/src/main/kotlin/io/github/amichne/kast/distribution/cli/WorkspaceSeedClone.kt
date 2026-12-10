package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.io.UncheckedIOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.Serializable

@Serializable
internal enum class WorkspaceSeedCloneStage {
    SOURCE_ADMISSION,
    CLONE,

    /** The byte copy that replaces a clone the filesystem refused. */
    COPY,
}

/** Why no clone was made. Seeding is skipped, and the receipt names this cause. */
@Serializable
internal enum class WorkspaceSeedCloneUnsupported {
    /** The operating system or processor has no qualified clone call. */
    PLATFORM,

    /** macOS clones only on APFS. */
    FILESYSTEM,

    /** The source and the destination are on different filesystems, which cannot share blocks. */
    SEPARATE_FILESYSTEMS,

    /** The C library exports no clone call. */
    CLONE_CALL_ABSENT,

    /** The filesystem refused to share blocks, as ext4, tmpfs, and XFS without reflink do. */
    REFLINK_REFUSED,
}

internal sealed interface WorkspaceSeedClone {
    data object Completed : WorkspaceSeedClone

    data class Unsupported(val cause: WorkspaceSeedCloneUnsupported) : WorkspaceSeedClone

    data class Failed(val stage: WorkspaceSeedCloneStage) : WorkspaceSeedClone
}

/** The native call that makes one file share another's blocks. None falls back to a byte copy or a hard link. */
internal sealed interface FileCloneMechanism {
    /** `clonefile` on macOS APFS. */
    data object ApfsClonefile : FileCloneMechanism

    /** `ioctl(FICLONE)` on Linux: btrfs, XFS with reflink, and overlayfs over either. */
    data class LinuxFiclone(val architecture: LinuxArchitecture) : FileCloneMechanism

    companion object {
        fun of(platform: ContainerPlatform): FileCloneMechanism =
            when (platform) {
                ContainerPlatform.MACOS_ARM64,
                ContainerPlatform.MACOS_X64 -> ApfsClonefile
                ContainerPlatform.LINUX_X64 -> LinuxFiclone(LinuxArchitecture.X86_64)
                ContainerPlatform.LINUX_ARM64 -> LinuxFiclone(LinuxArchitecture.AARCH64)
            }
    }
}

/** `O_NOFOLLOW` is the one open flag of this clone whose value differs between the Linux architectures. */
internal enum class LinuxArchitecture(val noFollow: Int) {
    X86_64(X86_64_O_NOFOLLOW),
    AARCH64(AARCH64_O_NOFOLLOW),
}

/** The C `errno` that one native call left. */
@JvmInline internal value class Errno(val code: Int)

/** One native file clone, as the kernel answered it. */
internal sealed interface FileCloneOutcome {
    data object Cloned : FileCloneOutcome

    /** The clone call refused. Only its error number can show that the filesystem cannot share blocks. */
    data class Refused(val errno: Errno) : FileCloneOutcome

    /** Opening or closing a file failed, which no filesystem capability explains. */
    data class FileUnavailable(val errno: Errno) : FileCloneOutcome
}

/** Clones one admitted regular file to a destination path that does not exist yet. */
internal fun interface FileCloneCall {
    fun clone(source: Path, target: Path): FileCloneOutcome
}

internal fun cloneWorkspaceSystem(source: Path, destination: Path, scope: WorkspaceSeedScope): WorkspaceSeedClone =
    when (val platform = ContainerPlatform.current()) {
        is Refinement.Rejected -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.PLATFORM)
        is Refinement.Refined ->
            cloneWorkspaceSystem(source, destination, FileCloneMechanism.of(platform.value), scope, ::bindFileClone)
    }

/**
 * Clones the seed storage file by file. The first refusal ends the clone, and the caller discards the partial
 * destination before it publishes anything.
 */
internal fun cloneWorkspaceSystem(
    source: Path,
    destination: Path,
    mechanism: FileCloneMechanism,
    scope: WorkspaceSeedScope,
    bind: (FileCloneMechanism) -> Refinement<FileCloneCall, WorkspaceSeedCloneUnsupported>,
): WorkspaceSeedClone {
    var stage = WorkspaceSeedCloneStage.SOURCE_ADMISSION
    return try {
        if (admitPrivateContainerDirectory(source) is Refinement.Rejected) return WorkspaceSeedClone.Failed(stage)
        val store = Files.getFileStore(source)
        when (val admitted = admitCloneFilesystem(mechanism, store.type())) {
            is Refinement.Rejected -> return WorkspaceSeedClone.Unsupported(admitted.failure)
            is Refinement.Refined -> Unit
        }
        if (store != Files.getFileStore(destination))
            return WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.SEPARATE_FILESYSTEMS)
        val call =
            when (val bound = bind(mechanism)) {
                is Refinement.Rejected -> return WorkspaceSeedClone.Unsupported(bound.failure)
                is Refinement.Refined -> bound.value
            }
        val paths =
            when (val selected = workspaceSeedFiles(source, scope)) {
                is Refinement.Rejected -> return WorkspaceSeedClone.Failed(stage)
                is Refinement.Refined -> selected.value
            }
        stage = WorkspaceSeedCloneStage.CLONE
        cloneWorkspaceFiles(source, destination, paths, mechanism, call)
    } catch (_: IOException) {
        WorkspaceSeedClone.Failed(stage)
    } catch (_: UncheckedIOException) {
        WorkspaceSeedClone.Failed(stage)
    } catch (_: SecurityException) {
        WorkspaceSeedClone.Failed(stage)
    }
}

/** APFS is the only macOS filesystem with `clonefile`. On Linux the kernel's answer to the first clone decides. */
internal fun admitCloneFilesystem(
    mechanism: FileCloneMechanism,
    type: String,
): Refinement<Unit, WorkspaceSeedCloneUnsupported> =
    when (mechanism) {
        FileCloneMechanism.ApfsClonefile ->
            if (type == "apfs") Refinement.Refined(Unit)
            else Refinement.Rejected(WorkspaceSeedCloneUnsupported.FILESYSTEM)
        // A filesystem name does not prove reflink support: XFS may be formatted without it.
        is FileCloneMechanism.LinuxFiclone -> Refinement.Refined(Unit)
    }

/** Names a refusal that shows the filesystem cannot share blocks. Every other error number fails the clone. */
internal fun cloneRefusal(mechanism: FileCloneMechanism, errno: Errno): WorkspaceSeedClone =
    when (mechanism) {
        FileCloneMechanism.ApfsClonefile ->
            when (errno.code) {
                EXDEV -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.SEPARATE_FILESYSTEMS)
                DARWIN_ENOTSUP -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
                // Parses an open error number into the closed clone failure.
                else -> WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE)
            }
        is FileCloneMechanism.LinuxFiclone ->
            when (errno.code) {
                EXDEV -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.SEPARATE_FILESYSTEMS)
                // ioctl_ficlone(2): EOPNOTSUPP and EINVAL report a filesystem that cannot reflink these files.
                // ENOTTY reports a file whose filesystem has no clone operation at all.
                LINUX_EOPNOTSUPP,
                EINVAL,
                ENOTTY -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
                // Parses an open error number into the closed clone failure.
                else -> WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE)
            }
    }

internal fun workspaceSeedFiles(source: Path, scope: WorkspaceSeedScope): Refinement<List<Path>, ContainerFailure> {
    val paths = mutableListOf<Path>()
    for (storage in scope.storage(source)) {
        val remaining = MAXIMUM_PROFILE_FILES + 1 - paths.size
        Files.walk(storage).use { walk -> paths += walk.limit(remaining.toLong()).toList() }
        if (paths.size > MAXIMUM_PROFILE_FILES) return Refinement.Rejected(ContainerFailure.CAPACITY_EXCEEDED)
    }
    val owner = Files.getOwner(source, NOFOLLOW_LINKS)
    for (path in paths) {
        if (Files.getOwner(path, NOFOLLOW_LINKS) != owner) return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS))
            return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    }
    return Refinement.Refined(paths)
}

private fun cloneWorkspaceFiles(
    source: Path,
    destination: Path,
    paths: List<Path>,
    mechanism: FileCloneMechanism,
    call: FileCloneCall,
): WorkspaceSeedClone {
    for (path in paths) {
        val target = destination.resolve(source.relativize(path))
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            Files.createDirectory(target, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
            continue
        }
        when (val cloned = call.clone(path, target)) {
            FileCloneOutcome.Cloned -> Unit
            is FileCloneOutcome.Refused -> return cloneRefusal(mechanism, cloned.errno)
            is FileCloneOutcome.FileUnavailable -> return WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE)
        }
    }
    return WorkspaceSeedClone.Completed
}

/**
 * Copies the seed storage byte for byte into an empty private destination, for a recipient whose filesystem cannot
 * clone. The source admission is the clone's own, so a copy reads nothing a clone would refuse.
 */
internal fun copyWorkspaceSystem(
    source: Path,
    destination: Path,
    scope: WorkspaceSeedScope,
): Refinement<Unit, WorkspaceSeedCloneStage> {
    var stage = WorkspaceSeedCloneStage.SOURCE_ADMISSION
    return try {
        if (admitPrivateContainerDirectory(source) is Refinement.Rejected) return Refinement.Rejected(stage)
        val paths =
            when (val selected = workspaceSeedFiles(source, scope)) {
                is Refinement.Rejected -> return Refinement.Rejected(stage)
                is Refinement.Refined -> selected.value
            }
        stage = WorkspaceSeedCloneStage.COPY
        for (path in paths) {
            val target = destination.resolve(source.relativize(path))
            if (Files.isDirectory(path, NOFOLLOW_LINKS))
                Files.createDirectory(target, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
            else Files.copy(path, target, NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES)
        }
        Refinement.Refined(Unit)
    } catch (_: IOException) {
        Refinement.Rejected(stage)
    } catch (_: UncheckedIOException) {
        Refinement.Rejected(stage)
    } catch (_: SecurityException) {
        Refinement.Rejected(stage)
    }
}

/** Binds the native calls once per clone. A missing C symbol means this platform cannot clone. */
internal fun bindFileClone(mechanism: FileCloneMechanism): Refinement<FileCloneCall, WorkspaceSeedCloneUnsupported> {
    val errno = Linker.Option.captureCallState("errno")
    return when (mechanism) {
        FileCloneMechanism.ApfsClonefile ->
            when (
                val clonefile =
                    nativeCall("clonefile", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT), errno)
            ) {
                is Refinement.Rejected -> clonefile
                is Refinement.Refined -> Refinement.Refined(ApfsClonefileCall(clonefile.value))
            }
        is FileCloneMechanism.LinuxFiclone -> {
            // open(2) and ioctl(2) are variadic; their third argument is the first variadic one.
            val variadic = Linker.Option.firstVariadicArg(2)
            val open = nativeCall("open", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT), variadic, errno)
            val ioctl =
                nativeCall("ioctl", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT), variadic, errno)
            val close = nativeCall("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT), errno)
            when {
                open is Refinement.Refined && ioctl is Refinement.Refined && close is Refinement.Refined ->
                    Refinement.Refined(LinuxFicloneCall(open.value, ioctl.value, close.value, mechanism.architecture))
                else -> Refinement.Rejected(WorkspaceSeedCloneUnsupported.CLONE_CALL_ABSENT)
            }
        }
    }
}

private fun nativeCall(
    name: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
): Refinement<MethodHandle, WorkspaceSeedCloneUnsupported> {
    val linker = Linker.nativeLinker()
    val symbol = linker.defaultLookup().find(name)
    return if (symbol.isEmpty) Refinement.Rejected(WorkspaceSeedCloneUnsupported.CLONE_CALL_ABSENT)
    else Refinement.Refined(linker.downcallHandle(symbol.get(), descriptor, *options))
}

private class ApfsClonefileCall(private val clonefile: MethodHandle) : FileCloneCall {
    override fun clone(source: Path, target: Path): FileCloneOutcome =
        Arena.ofConfined().use { arena ->
            val state = arena.allocate(Linker.Option.captureStateLayout())
            val result =
                clonefile.invokeWithArguments(
                    state,
                    arena.allocateFrom(source.toString()),
                    arena.allocateFrom(target.toString()),
                    CLONE_NOFOLLOW,
                ) as Int
            if (result == 0) FileCloneOutcome.Cloned else FileCloneOutcome.Refused(errno(state))
        }
}

/**
 * Creates the destination exclusively, then asks the kernel to share the source's blocks with it. When the kernel
 * refuses, the empty destination stays for the caller, which discards it with the rest of the partial clone.
 */
private class LinuxFicloneCall(
    private val open: MethodHandle,
    private val ioctl: MethodHandle,
    private val close: MethodHandle,
    private val architecture: LinuxArchitecture,
) : FileCloneCall {
    override fun clone(source: Path, target: Path): FileCloneOutcome {
        val mode = Files.getPosixFilePermissions(source, NOFOLLOW_LINKS).sumOf(::permissionBit)
        val reading = O_RDONLY or O_CLOEXEC or architecture.noFollow
        val creating = O_WRONLY or O_CREAT or O_EXCL or O_CLOEXEC or architecture.noFollow
        return Arena.ofConfined().use { arena ->
            val state = arena.allocate(Linker.Option.captureStateLayout())
            val input = open.invokeWithArguments(state, arena.allocateFrom(source.toString()), reading, 0) as Int
            if (input < 0) return@use FileCloneOutcome.FileUnavailable(errno(state))
            try {
                val output =
                    open.invokeWithArguments(state, arena.allocateFrom(target.toString()), creating, mode) as Int
                if (output < 0) return@use FileCloneOutcome.FileUnavailable(errno(state))
                val cloned = ioctl.invokeWithArguments(state, output, FICLONE, input) as Int
                // Read the refusal before close can overwrite errno.
                val refusal = errno(state)
                val closed = close.invokeWithArguments(state, output) as Int
                if (cloned != 0) FileCloneOutcome.Refused(refusal)
                else if (closed != 0) FileCloneOutcome.FileUnavailable(errno(state)) else FileCloneOutcome.Cloned
            } finally {
                // The read-only source descriptor holds no written state, so its close result cannot change the clone.
                close.invokeWithArguments(state, input)
            }
        }
    }
}

private fun errno(state: MemorySegment): Errno =
    Errno(state.get(JAVA_INT, Linker.Option.captureStateLayout().byteOffset(groupElement("errno"))))

private fun permissionBit(permission: PosixFilePermission): Int =
    when (permission) {
        PosixFilePermission.OWNER_READ -> S_IRUSR
        PosixFilePermission.OWNER_WRITE -> S_IWUSR
        PosixFilePermission.OWNER_EXECUTE -> S_IXUSR
        PosixFilePermission.GROUP_READ -> S_IRGRP
        PosixFilePermission.GROUP_WRITE -> S_IWGRP
        PosixFilePermission.GROUP_EXECUTE -> S_IXGRP
        PosixFilePermission.OTHERS_READ -> S_IROTH
        PosixFilePermission.OTHERS_WRITE -> S_IWOTH
        PosixFilePermission.OTHERS_EXECUTE -> S_IXOTH
    }

// Error numbers and open flags that Linux x86_64 and aarch64 share (asm-generic); macOS values are named as such.
private const val EXDEV = 18
private const val EINVAL = 22
private const val ENOTTY = 25
private const val DARWIN_ENOTSUP = 45
private const val LINUX_EOPNOTSUPP = 95
private const val CLONE_NOFOLLOW = 0x1
private const val O_RDONLY = 0x0
private const val O_WRONLY = 0x1
private const val O_CREAT = 0x40
private const val O_EXCL = 0x80
private const val O_CLOEXEC = 0x80000

/** linux/fcntl.h: 0400000 on x86_64 and 0100000 on arm64. */
private const val X86_64_O_NOFOLLOW = 0x20000
private const val AARCH64_O_NOFOLLOW = 0x8000

// Permission bits from sys/stat.h, the same on Linux and macOS.
private const val S_IRUSR = 0x100
private const val S_IWUSR = 0x80
private const val S_IXUSR = 0x40
private const val S_IRGRP = 0x20
private const val S_IWGRP = 0x10
private const val S_IXGRP = 0x8
private const val S_IROTH = 0x4
private const val S_IWOTH = 0x2
private const val S_IXOTH = 0x1

/** `_IOW(0x94, 9, int)` from linux/fs.h. */
private const val FICLONE = 0x40049409L

/** Only the unpublished recipient is erased; failed cleanup rejects creation instead of publishing partial indexes. */
internal fun discardWorkspaceSeed(system: Path): Refinement<Unit, ContainerFailure> {
    when (val admitted = admitPrivateContainerDirectory(system)) {
        is Refinement.Rejected -> return admitted
        is Refinement.Refined -> Unit
    }
    try {
        val paths = Files.walk(system).use { it.limit(MAXIMUM_PROFILE_FILES + 1).toList() }
        if (paths.size > MAXIMUM_PROFILE_FILES) return Refinement.Rejected(ContainerFailure.CAPACITY_EXCEEDED)
        for (path in paths.sortedDescending()) {
            if (path == system) continue
            Files.delete(path)
        }
    } catch (failure: UncheckedIOException) {
        throw IOException(failure)
    }
    return Refinement.Refined(Unit)
}
