package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RuntimeContentTimesTest {
    @Test
    fun `two machines give the indexed files of one runtime the same times`(@TempDir temporary: Path) {
        val times =
            listOf("producer" to 1_000L, "consumer" to 2_000L).map { (machine, installed) ->
                val store = timesStore(Files.createDirectory(temporary.resolve(machine)))
                val runtime = installedAt(store, FileTime.fromMillis(installed))
                createWorkspace(store, temporary.resolve("$machine-workspace"), runtime)
                indexedFiles(runtime).map(Files::getLastModifiedTime)
            }
        assertEquals(times.first(), times.last())
    }

    @Test
    fun `the first workspace changes the times and the second one leaves the files alone`(@TempDir temporary: Path) {
        val store = timesStore(temporary)
        val runtime = installedAt(store, FileTime.fromMillis(1_000))
        val records = listOf("manifest.json", "runtime.json").map(runtime.root::resolve)
        val admitted = records.map(::changed)
        createWorkspace(store, temporary.resolve("first"), runtime)
        val settled = indexedFiles(runtime).map(::changed)
        createWorkspace(store, temporary.resolve("second"), runtime)
        assertEquals(settled, indexedFiles(runtime).map(::changed))
        // Product admission binds the change time of these records, so they must stay as installed.
        assertEquals(admitted, records.map(::changed))
    }

    @Test
    fun `an executable keeps its time`(@TempDir temporary: Path) {
        val store = timesStore(temporary)
        val installed = FileTime.fromMillis(1_000)
        val runtime = installedAt(store, installed)
        createWorkspace(store, temporary.resolve("workspace"), runtime)
        val launcher = runtime.manifest.files.filterIsInstance<RuntimeArchiveEntry.File>().single { it.executable }
        assertEquals(installed, Files.getLastModifiedTime(runtime.root.resolve(launcher.path)))
        assertNotEquals(installed, Files.getLastModifiedTime(indexedFiles(runtime).first()))
    }

    @Test
    fun `a runtime with an absent file still gets a workspace`(@TempDir temporary: Path) {
        val store = timesStore(temporary)
        val runtime = installedAt(store, FileTime.fromMillis(1_000))
        assertEquals(RuntimeContentTimes.FIXED, runtime.settleContentTimes())
        assertEquals(RuntimeContentTimes.CURRENT, runtime.settleContentTimes())
        val absent = indexedFiles(runtime).single { it.fileName.toString() == "kast-managed-headless.jar" }
        Files.setPosixFilePermissions(absent.parent, containerDirectoryMode)
        Files.delete(absent)
        assertEquals(RuntimeContentTimes.UNAVAILABLE, runtime.settleContentTimes())
        createWorkspace(store, temporary.resolve("workspace"), runtime)
    }
}

/** An installer that is older than this Control leaves the time of the installation on each file. */
private fun installedAt(store: ContainerStore, time: FileTime): AdmittedContainerRuntime =
    containerRuntimeFixture(store).also { runtime ->
        for (entry in runtime.manifest.files) Files.setLastModifiedTime(runtime.root.resolve(entry.path), time)
    }

private fun indexedFiles(runtime: AdmittedContainerRuntime): List<Path> =
    runtime.manifest.files
        .filterIsInstance<RuntimeArchiveEntry.File>()
        .filter { !it.executable }
        .map { runtime.root.resolve(it.path) }

private fun createWorkspace(store: ContainerStore, directory: Path, runtime: AdmittedContainerRuntime) {
    val workspace = Files.createDirectory(directory).toRealPath()
    val name = workspace.fileName.toString()
    val created =
        store.create(
            ContainerCommand.Create(name = name, root = null, gradleHome = null, json = false),
            workspace,
            runtime,
        )
    check(created is Refinement.Refined) { created.toString() }
}

private fun changed(path: Path): FileTime = Files.getAttribute(path, "unix:ctime", NOFOLLOW_LINKS) as FileTime

private fun timesStore(temporary: Path): ContainerStore =
    ContainerStore(
        temporary.toRealPath().resolve("store"),
        (ContainerPlatform.current() as Refinement.Refined).value,
    )
