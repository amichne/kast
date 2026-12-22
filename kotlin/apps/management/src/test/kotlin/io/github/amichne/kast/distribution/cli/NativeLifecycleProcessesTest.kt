package io.github.amichne.kast.distribution.cli

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeLifecycleProcessesTest {
    @TempDir lateinit var temporary: Path

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
    @org.junit.jupiter.api.Timeout(10)
    fun `zombie is retired without signalling its still live parent`() {
        val parent =
            ProcessBuilder(
                    "python3",
                    "-c",
                    "import os,sys; pid=os.fork(); os._exit(0) if pid == 0 else None; " +
                        "os.waitid(os.P_PID,pid,os.WEXITED|os.WNOWAIT); " +
                        "print(pid,flush=True); sys.stdin.readline(); os.waitpid(pid,0)",
                )
                .start()
        try {
            val pid = parent.inputReader().readLine().toLong()
            assertTrue(ProcessHandle.of(pid).isPresent)
            assertEquals(LifecycleProcessObservation.Absent, NativeLifecycleProcesses.observe(pid))
            assertTrue(parent.isAlive)
        } finally {
            parent.outputStream.close()
            assertEquals(0, parent.waitFor())
        }
    }

    @Test
    fun `force reset native adapter retires an exactly scoped disposable JVM without receipt ownership`() {
        withResetChild { fixture, child ->
            val observed = NativeLifecycleProcesses.observe(child.pid()) as LifecycleProcessObservation.Present
            val selected = ResetScopedProcess.select(observed.snapshot, fixture.root) as ResetProcessSelection.Selected
            val observations = mutableListOf<ResetProcessObservation>()
            assertEquals(
                LifecycleProcessObservation.Absent,
                NativeForceDaemonRuntime.retireObserved(
                    selected.process,
                    java.time.Duration.ofSeconds(5),
                    observations::add,
                ),
            )
            assertEquals(
                listOf(
                    ResetProcessObservation(
                        child.pid(),
                        ResetProcessStage.REVALIDATE,
                        ResetProcessResult.IDENTITY_VERIFIED,
                    ),
                    ResetProcessObservation(
                        child.pid(),
                        ResetProcessStage.SOCKET_CAPTURE,
                        ResetProcessResult.IDENTITY_VERIFIED,
                    ),
                    ResetProcessObservation(
                        child.pid(),
                        ResetProcessStage.REVALIDATE,
                        ResetProcessResult.IDENTITY_VERIFIED,
                    ),
                    ResetProcessObservation(
                        child.pid(),
                        ResetProcessStage.REVALIDATE,
                        ResetProcessResult.IDENTITY_VERIFIED,
                    ),
                    ResetProcessObservation(child.pid(), ResetProcessStage.VERIFY, ResetProcessResult.RETIRED),
                    ResetProcessObservation(
                        child.pid(),
                        ResetProcessStage.SOCKET_RETIREMENT,
                        ResetProcessResult.RETIRED,
                    ),
                ),
                observations,
            )
            assertFalse(child.isAlive)
        }
    }

    @Test
    fun `native identity mismatch emits finite stage evidence and never signals the child`() {
        withResetChild { fixture, child ->
            val observed = NativeLifecycleProcesses.observe(child.pid()) as LifecycleProcessObservation.Present
            val altered =
                ResetScopedProcess.select(
                    observed.snapshot.copy(arguments = observed.snapshot.arguments + "unexpected"),
                    fixture.root,
                ) as ResetProcessSelection.Selected
            val observations = mutableListOf<ResetProcessObservation>()
            assertEquals(
                LifecycleProcessObservation.Unavailable,
                NativeForceDaemonRuntime.retireObserved(
                    altered.process,
                    java.time.Duration.ofSeconds(5),
                    observations::add,
                ),
            )
            assertEquals(
                listOf(
                    ResetProcessObservation(
                        child.pid(),
                        ResetProcessStage.REVALIDATE,
                        ResetProcessResult.IDENTITY_REJECTED,
                    )
                ),
                observations,
            )
            assertTrue(child.isAlive)
        }
    }

    private fun withResetChild(block: (LifecycleFixture, Process) -> Unit) {
        val fixture = createLifecycleFixture(temporary)
        val jar = createChildJar(fixture.installation)
        val child =
            ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin/java").toString(),
                    "-cp",
                    jar.toString(),
                    "io.github.amichne.kast.cli.publicshell.KastPublicCliMain",
                )
                .start()
        val reader = Executors.newSingleThreadExecutor()
        try {
            assertEquals("ready", reader.submit<String> { child.inputReader().readLine() }.get(5, TimeUnit.SECONDS))
            block(fixture, child)
        } finally {
            child.destroyForcibly()
            reader.shutdownNow()
        }
    }

    private fun qualifyChildJar(fixture: LifecycleFixture, jar: Path) {
        val manifest = (readBundledManifest(fixture.installation) as BundledManifestRead.Read).manifest
        Files.writeString(
            fixture.installation.resolve("installation.json"),
            managementJson.encodeToString(
                FixtureLifecycleManifest(
                    3,
                    "1.2.3",
                    fixture.installation.toString(),
                    manifest.payloadFiles.map {
                        if (it.path == "lib/kast.jar") it.copy(sha256 = "sha256:${sha256(jar)}") else it
                    },
                )
            ),
        )
    }

    private fun createChildJar(installation: Path): Path {
        val source = temporary.resolve("KastPublicCliMain.java")
        Files.writeString(source, checkNotNull(javaClass.getResource("/lifecycle/KastPublicCliMain.java")).readText())
        val classes = Files.createDirectory(temporary.resolve("classes"))
        assertEquals(
            0,
            ToolProvider.getSystemJavaCompiler()
                .run(
                    null,
                    null,
                    null,
                    "-d",
                    classes.toString(),
                    source.toString(),
                ),
        )
        val relative = "io/github/amichne/kast/cli/publicshell/KastPublicCliMain.class"
        val jar = installation.resolve("lib/kast.jar")
        JarOutputStream(Files.newOutputStream(jar)).use {
            it.putNextEntry(JarEntry(relative))
            it.write(Files.readAllBytes(classes.resolve(relative)))
            it.closeEntry()
        }
        return jar
    }
}
