package io.github.amichne.kast.platform.process

import io.github.amichne.kast.distribution.contract.RuntimeTarget
import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.distribution.managed.ManagedHeadlessInstallation
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunch
import io.github.amichne.kast.distribution.managed.managedHeadlessFixture
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.filesystem.HostProcessMarker
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/** Each case starts a real child, which reports the marker that IntelliJ would read in its place. */
class HostProcessMarkerTest {
    private val self = ProcessHandle.current()
    private val started = self.info().startInstant().orElseThrow()

    @Test
    fun `a launch removes the marker of a Host whose number a later process has`(@TempDir root: Path) {
        assertEquals(
            listOf("host_process_marker=EXITED_WRITER", "none"),
            launchWith(root, "${self.pid()}", beforeSelf()),
        )
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `a launch removes the marker of a Host whose number a later thread has`(@TempDir root: Path) {
        val thread =
            Files.list(Path.of("/proc/self/task")).use { tasks ->
                tasks.map { it.fileName.toString() }.filter { it != "${self.pid()}" }.findFirst().orElseThrow()
            }
        assertTrue(ProcessHandle.of(thread.toLong()).isPresent, "IntelliJ would take this thread for a process")
        assertEquals(listOf("host_process_marker=EXITED_WRITER", "none"), launchWith(root, thread, beforeSelf()))
    }

    @Test
    fun `a launch removes the marker of an absent process`(@TempDir root: Path) {
        val exited = ProcessBuilder("/usr/bin/true").start()
        assertEquals(0, exited.waitFor())
        assertEquals(
            listOf("host_process_marker=EXITED_WRITER", "none"),
            launchWith(root, "${exited.pid()}", Instant.now()),
        )
    }

    @Test
    fun `a launch removes the marker of a Host that no parent reaped`(@TempDir root: Path) {
        val processes = Files.createDirectories(root.resolve("proc/${self.pid()}")).parent
        Files.writeString(processes.resolve("${self.pid()}/stat"), "${self.pid()} (idea) x) Z 1 1")
        val profile = Files.createDirectory(root.resolve("profile"))
        Files.writeString(profile.resolve(".lock"), "${self.pid()}")
        assertEquals(HostProcessMarker.EXITED_WRITER, observeHostMarker(profile, processes))
    }

    @Test
    fun `a launch keeps the marker of a process that can be its writer`(@TempDir root: Path) {
        assertEquals(
            listOf("host_process_marker=POSSIBLE_WRITER", "${self.pid()}"),
            launchWith(root, "${self.pid()}", started.plusSeconds(60)),
        )
    }

    @Test
    fun `a launch keeps a marker that names no process`(@TempDir root: Path) {
        for ((index, content) in listOf("0", "-1", "12 ", "12345678901").withIndex()) {
            val directory = Files.createDirectory(root.resolve("case-$index"))
            assertEquals(
                listOf("host_process_marker=UNREADABLE", content.trim()),
                launchWith(directory, content, beforeSelf()).map(String::trim),
            )
        }
    }

    @Test
    fun `a linked marker and its target stay`(@TempDir root: Path) {
        val target = Files.writeString(root.resolve("target"), "${self.pid()}")
        Files.setLastModifiedTime(target, FileTime.from(beforeSelf()))
        val marker = Files.createSymbolicLink(root.resolve(".lock"), target)
        assertEquals(HostProcessMarker.UNREADABLE, observeHostMarker(root))
        assertTrue(Files.exists(marker, NOFOLLOW_LINKS) && Files.exists(target))
    }

    private fun beforeSelf(): Instant = started.minusSeconds(60)

    private fun launchWith(directory: Path, content: String, writtenAt: Instant): List<String> {
        val fixture = managedHeadlessFixture(directory)
        val installation =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        val specification =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessLaunch>>(
                    ManagedHeadlessLaunch.prepare(
                        runtime = installation,
                        executablePath = "/usr/bin:/bin",
                        idleShutdown = HostIdleShutdown.Disabled,
                        maxHeap = HostHeapPolicy.Inherit,
                        readLimits = ReadLimits.Default,
                    )
                )
                .value
        val marker = Files.writeString(installation.config.resolve(".lock"), content)
        Files.setLastModifiedTime(marker, FileTime.from(writtenAt))
        Files.writeString(
            Path.of(installation.launch.executable),
            "#!/bin/sh\nif [ -e '$marker' ]; then cat '$marker'; else echo none; fi\n",
        )
        val child =
            assertInstanceOf<Refinement.Refined<HostChild>>(
                    HostProcessPlatform.forTarget(RuntimeTarget.LINUX_X64).start(specification)
                )
                .value
        assertEquals(0, child.exitStatus().toCompletableFuture().get(10, TimeUnit.SECONDS))
        return Files.readAllLines(specification.launcherLog).drop(1)
    }
}
