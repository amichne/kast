package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceSeedCloneTest {
    private val linux = FileCloneMechanism.LinuxFiclone(LinuxArchitecture.X86_64)

    @Test
    fun `a reflink clone makes each directory and clones each file once`(@TempDir temporary: Path) {
        val (source, destination) = seedStorage(temporary)
        val call = ScriptedClone(source, destination, "caches/records.dat" to cloned, "index/data" to cloned)
        assertEquals(
            WorkspaceSeedClone.Completed,
            cloneWorkspaceSystem(source, destination, linux, WorkspaceSeedScope.INDEX) { bound(call) },
        )
        call.assertConsumed()
        assertEquals(setOf("caches", "index"), children(destination))
        assertEquals(containerDirectoryMode, Files.getPosixFilePermissions(destination.resolve("index")))
    }

    @Test
    fun `the workspace scope also clones the project storage the donor has`(@TempDir temporary: Path) {
        val (source, destination) = seedStorage(temporary)
        Files.writeString(Files.createDirectories(source.resolve("projects/one")).resolve("cache.data"), "model")
        val call =
            ScriptedClone(
                source,
                destination,
                "caches/records.dat" to cloned,
                "index/data" to cloned,
                "projects/one/cache.data" to cloned,
            )
        assertEquals(
            WorkspaceSeedClone.Completed,
            cloneWorkspaceSystem(source, destination, linux, WorkspaceSeedScope.WORKSPACE) { bound(call) },
        )
        call.assertConsumed()
        assertEquals(setOf("caches", "index", "projects"), children(destination))
    }

    @Test
    fun `the index scope leaves project storage behind`(@TempDir temporary: Path) {
        val (source, destination) = seedStorage(temporary)
        Files.writeString(
            Files.createDirectories(source.resolve("kast-projects/one")).resolve("workspace.xml"),
            "model",
        )
        val call = ScriptedClone(source, destination, "caches/records.dat" to cloned, "index/data" to cloned)
        assertEquals(
            WorkspaceSeedClone.Completed,
            cloneWorkspaceSystem(source, destination, linux, WorkspaceSeedScope.INDEX) { bound(call) },
        )
        call.assertConsumed()
        assertEquals(setOf("caches", "index"), children(destination))
    }

    @Test
    fun `the first refusal names its cause and clones nothing more`(@TempDir temporary: Path) {
        val cases =
            listOf(
                Triple(linux, LINUX_EOPNOTSUPP, unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)),
                Triple(linux, EINVAL, unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)),
                Triple(linux, ENOTTY, unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)),
                Triple(linux, EXDEV, unsupported(WorkspaceSeedCloneUnsupported.SEPARATE_FILESYSTEMS)),
                Triple(linux, EIO, WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE)),
                Triple(
                    FileCloneMechanism.LinuxFiclone(LinuxArchitecture.AARCH64),
                    LINUX_EOPNOTSUPP,
                    unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED),
                ),
                Triple(
                    FileCloneMechanism.ApfsClonefile,
                    DARWIN_ENOTSUP,
                    unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED),
                ),
                Triple(
                    FileCloneMechanism.ApfsClonefile,
                    EXDEV,
                    unsupported(WorkspaceSeedCloneUnsupported.SEPARATE_FILESYSTEMS),
                ),
                // Linux EOPNOTSUPP is no macOS refusal code.
                Triple(
                    FileCloneMechanism.ApfsClonefile,
                    LINUX_EOPNOTSUPP,
                    WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE),
                ),
            )
        for ((index, case) in cases.withIndex()) {
            val (mechanism, errno, expected) = case
            val (source, destination) = seedStorage(Files.createDirectory(temporary.resolve("$index")))
            val refused = FileCloneOutcome.Refused(Errno(errno))
            val call = ScriptedClone(source, destination, "caches/records.dat" to refused)
            // macOS admits only APFS, so the APFS cases run on the filesystem the test runs on, under its own name.
            val type = Files.getFileStore(source).type()
            val admitted = if (mechanism == FileCloneMechanism.ApfsClonefile && type != "apfs") continue else mechanism
            assertEquals(
                expected,
                cloneWorkspaceSystem(source, destination, admitted, WorkspaceSeedScope.INDEX) { bound(call) },
                "$case",
            )
            call.assertConsumed()
            assertFalse(Files.exists(destination.resolve("index"), NOFOLLOW_LINKS), "$case")
        }
    }

    @Test
    fun `an unavailable file fails the clone stage`(@TempDir temporary: Path) {
        val (source, destination) = seedStorage(temporary)
        val call =
            ScriptedClone(source, destination, "caches/records.dat" to FileCloneOutcome.FileUnavailable(Errno(EEXIST)))
        assertEquals(
            WorkspaceSeedClone.Failed(WorkspaceSeedCloneStage.CLONE),
            cloneWorkspaceSystem(source, destination, linux, WorkspaceSeedScope.INDEX) { bound(call) },
        )
        call.assertConsumed()
    }

    @Test
    fun `an absent clone call is unsupported before any directory is made`(@TempDir temporary: Path) {
        val (source, destination) = seedStorage(temporary)
        assertEquals(
            unsupported(WorkspaceSeedCloneUnsupported.CLONE_CALL_ABSENT),
            cloneWorkspaceSystem(source, destination, linux, WorkspaceSeedScope.INDEX) {
                Refinement.Rejected(WorkspaceSeedCloneUnsupported.CLONE_CALL_ABSENT)
            },
        )
        assertEquals(emptySet<String>(), children(destination))
    }

    @Test
    fun `macOS admits only APFS and Linux leaves the decision to the kernel`() {
        assertEquals(Refinement.Refined(Unit), admitCloneFilesystem(FileCloneMechanism.ApfsClonefile, "apfs"))
        assertEquals(
            Refinement.Rejected(WorkspaceSeedCloneUnsupported.FILESYSTEM),
            admitCloneFilesystem(FileCloneMechanism.ApfsClonefile, "hfs"),
        )
        for (type in listOf("btrfs", "xfs", "overlay", "ext4", "tmpfs")) {
            assertEquals(Refinement.Refined(Unit), admitCloneFilesystem(linux, type), type)
        }
    }

    @Test
    fun `each platform selects its own clone call`() {
        assertEquals(FileCloneMechanism.ApfsClonefile, FileCloneMechanism.of(ContainerPlatform.MACOS_ARM64))
        assertEquals(FileCloneMechanism.ApfsClonefile, FileCloneMechanism.of(ContainerPlatform.MACOS_X64))
        assertEquals(linux, FileCloneMechanism.of(ContainerPlatform.LINUX_X64))
        assertEquals(
            FileCloneMechanism.LinuxFiclone(LinuxArchitecture.AARCH64),
            FileCloneMechanism.of(ContainerPlatform.LINUX_ARM64),
        )
        // linux/fcntl.h: O_NOFOLLOW is 0400000 on x86_64 and 0100000 on arm64.
        assertEquals(0b100_000_000_000_000_000, LinuxArchitecture.X86_64.noFollow)
        assertEquals(0b1_000_000_000_000_000, LinuxArchitecture.AARCH64.noFollow)
    }

    @Test
    fun `the native clone shares blocks or names the refusal, and never copies`(@TempDir temporary: Path) {
        val storage = Files.createDirectory(temporary.resolve("索引 copy"))
        val (source, destination) = seedStorage(storage)
        val expected = nativeCloneExpectation(storage)
        assertEquals(expected, cloneWorkspaceSystem(source, destination, WorkspaceSeedScope.INDEX))
        val clone = destination.resolve("index/data")
        when (expected) {
            WorkspaceSeedClone.Completed -> {
                assertEquals("index", Files.readString(clone))
                // A hard link would share the inode, so the source would see the clone's writes.
                assertEquals(1, Files.getAttribute(clone, "unix:nlink", NOFOLLOW_LINKS))
                Files.writeString(clone, "changed")
                assertEquals("index", Files.readString(source.resolve("index/data")))
            }
            is WorkspaceSeedClone.Unsupported -> assertFalse(Files.exists(clone, NOFOLLOW_LINKS))
            is WorkspaceSeedClone.Failed -> error("the oracle never expects a failed clone")
        }
    }
}

/**
 * The expected result of a native clone in [directory], found without the adapter: macOS clones on APFS, and on Linux
 * GNU `cp --reflink=always` reports whether the filesystem shares blocks.
 */
internal fun nativeCloneExpectation(directory: Path): WorkspaceSeedClone =
    when ((ContainerPlatform.current() as Refinement.Refined).value) {
        ContainerPlatform.MACOS_ARM64,
        ContainerPlatform.MACOS_X64 ->
            if (Files.getFileStore(directory).type() == "apfs") WorkspaceSeedClone.Completed
            else WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.FILESYSTEM)
        ContainerPlatform.LINUX_X64,
        ContainerPlatform.LINUX_ARM64 -> {
            val probe = Files.createTempDirectory(directory, "reflink-probe")
            val original = Files.writeString(probe.resolve("original"), "probe")
            val copy =
                ProcessBuilder("cp", "--reflink=always", original.toString(), probe.resolve("clone").toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            check(copy.waitFor(30, TimeUnit.SECONDS)) { "cp --reflink=always did not exit" }
            if (copy.exitValue() == 0) WorkspaceSeedClone.Completed
            else WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
        }
    }

/** The seed receipt that a native clone in [directory] should leave, given the receipt of a completed clone. */
/** A filesystem that cannot clone makes the recipient copy instead; [seeded] names the donor either way. */
internal fun nativeSeedExpectation(
    directory: Path,
    seeded: (WorkspaceSeedTransfer) -> WorkspaceSeedResult,
): WorkspaceSeedResult =
    when (val clone = nativeCloneExpectation(directory)) {
        WorkspaceSeedClone.Completed -> seeded(WorkspaceSeedTransfer.Cloned)
        is WorkspaceSeedClone.Unsupported -> seeded(WorkspaceSeedTransfer.Copied(clone.cause))
        is WorkspaceSeedClone.Failed -> WorkspaceSeedResult.CloneFailed(clone.stage)
    }

/** A Host's seed storage: one file under each storage directory, so the walk order is fixed. */
private fun seedStorage(root: Path): Pair<Path, Path> {
    val real = root.toRealPath()
    val source = (privateContainerDirectory(real.resolve("source")) as Refinement.Refined).value
    val destination = (privateContainerDirectory(real.resolve("destination")) as Refinement.Refined).value
    Files.writeString(Files.createDirectory(source.resolve("caches")).resolve("records.dat"), "caches")
    Files.writeString(Files.createDirectory(source.resolve("index")).resolve("data"), "index")
    return source to destination
}

private fun children(directory: Path): Set<String> =
    Files.list(directory).use { paths -> paths.map { it.fileName.toString() }.toList().toSet() }

private fun bound(call: FileCloneCall): Refinement<FileCloneCall, WorkspaceSeedCloneUnsupported> =
    Refinement.Refined(call)

private fun unsupported(cause: WorkspaceSeedCloneUnsupported): WorkspaceSeedClone =
    WorkspaceSeedClone.Unsupported(cause)

private val cloned: FileCloneOutcome = FileCloneOutcome.Cloned

/** Answers each expected clone in order and rejects any other call. */
private class ScriptedClone(
    private val source: Path,
    private val destination: Path,
    vararg expected: Pair<String, FileCloneOutcome>,
) : FileCloneCall {
    private val remaining = ArrayDeque(expected.toList())

    override fun clone(source: Path, target: Path): FileCloneOutcome {
        val (relative, outcome) = remaining.removeFirstOrNull() ?: error("unexpected clone of $source")
        assertEquals(this.source.resolve(relative), source)
        assertEquals(destination.resolve(relative), target)
        assertFalse(Files.exists(target, NOFOLLOW_LINKS), "the clone target already exists")
        return outcome
    }

    fun assertConsumed() = assertEquals(emptyList<Pair<String, FileCloneOutcome>>(), remaining.toList())
}

// Error numbers as the kernels define them, written independently of the adapter.
private const val EIO = 5
private const val EEXIST = 17
private const val EXDEV = 18
private const val EINVAL = 22
private const val ENOTTY = 25
private const val DARWIN_ENOTSUP = 45
private const val LINUX_EOPNOTSUPP = 95
