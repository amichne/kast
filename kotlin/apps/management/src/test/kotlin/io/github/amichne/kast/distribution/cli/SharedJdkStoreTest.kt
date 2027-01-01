package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SharedJdkStoreTest {
    @Test
    fun `two Kast builds with the same JBR name one shared Java home`(@TempDir temporary: Path) {
        val store = jdkStore(temporary)
        val first = containerRuntimeFixture(store, "first build", jbr = JBR)
        val second = containerRuntimeFixture(store, "second build", jbr = JBR)
        assertNotEquals(first.root, second.root)
        val shared = SharedJdkStore(store)
        val home = requireNotNull(shared.javaHome(first))
        assertEquals(home, shared.javaHome(second))
        assertTrue(home.startsWith(store.root.resolve("shared/jdks")))
        assertEquals("java launcher", Files.readString(home.resolve("bin/java")))
        assertEquals(
            PosixFilePermissions.fromString("r--r--r--"),
            Files.getPosixFilePermissions(home.resolve("lib/modules")),
        )
        val changed = containerRuntimeFixture(store, "third build", jbr = JBR + ("lib/modules" to "changed"))
        assertNotEquals(home, shared.javaHome(changed))
    }

    @Test
    fun `two machines publish the same JBR with the same file times`(@TempDir temporary: Path) {
        val times =
            listOf("producer" to 1_000L, "consumer" to 2_000L).map { (machine, unpacked) ->
                val store = jdkStore(Files.createDirectory(temporary.resolve(machine)))
                val runtime = containerRuntimeFixture(store, jbr = JBR)
                val source = runtime.root.resolve("${store.platform.host}/jbr/lib/modules")
                Files.setLastModifiedTime(source, FileTime.fromMillis(unpacked))
                val home = requireNotNull(SharedJdkStore(store).javaHome(runtime))
                listOf("bin/java", "lib/modules").map { Files.getLastModifiedTime(home.resolve(it)) }
            }
        assertEquals(times.first(), times.last())
    }

    @Test
    fun `a runtime without a JBR or with changed bytes publishes nothing`(@TempDir temporary: Path) {
        val store = jdkStore(temporary)
        assertNull(SharedJdkStore(store).javaHome(containerRuntimeFixture(store)))
        val damaged = containerRuntimeFixture(store, "damaged build", jbr = JBR)
        val modules = damaged.root.resolve("${store.platform.host}/jbr/lib/modules")
        Files.setPosixFilePermissions(modules, PosixFilePermissions.fromString("rw-------"))
        Files.writeString(modules, "tampered")
        assertNull(SharedJdkStore(store).javaHome(damaged))
        Files.list(store.root.resolve("shared/jdks")).use { assertEquals(0, it.count()) }
    }

    @Test
    fun `a reader learns the shared Java home only after a workspace published it`(@TempDir temporary: Path) {
        val store = jdkStore(temporary)
        val runtime = containerRuntimeFixture(store, jbr = JBR)
        val shared = SharedJdkStore(store)
        assertNull(shared.published(runtime))
        assertEquals(runtime.root.resolve(runtime.manifest.platform.javaHome), shared.gradleJavaHome(runtime))
        assertTrue(Files.notExists(store.root.resolve("shared/jdks")), "a read must publish nothing")
        val home = requireNotNull(shared.javaHome(runtime))
        assertEquals(home, shared.published(runtime))
        assertEquals(home, shared.gradleJavaHome(runtime))
        val changed = containerRuntimeFixture(store, "other build", jbr = JBR + ("lib/modules" to "changed"))
        assertNull(shared.published(changed))
        assertNull(shared.published(containerRuntimeFixture(store, "no jbr")))
    }

    @Test
    fun `a new workspace records the shared Java home for its Host launch`(@TempDir temporary: Path) {
        val store = jdkStore(temporary)
        val runtime = containerRuntimeFixture(store, jbr = JBR)
        val workspace = Files.createDirectory(temporary.resolve("workspace")).toRealPath()
        val container =
            (store.create(ContainerCommand.Create("workspace", null, null, false), workspace, runtime)
                    as Refinement.Refined)
                .value
        val record =
            readContainerRecord<io.github.amichne.kast.distribution.managed.ManagedHeadlessGradleHome>(
                container.state.resolve("gradle-home.json")
            )
                as Refinement.Refined
        assertEquals(SharedJdkStore(store).javaHome(runtime)?.toString(), record.value.javaHome)
    }
}

/** Files of a JBR at the paths a macOS bundle and a Linux directory have in common below `jbr/`. */
private val JBR =
    mapOf(
        "Contents/Home/bin/java" to "java launcher",
        "Contents/Home/lib/modules" to "modules",
        "bin/java" to "java launcher",
        "lib/modules" to "modules",
    )

private fun jdkStore(temporary: Path): ContainerStore =
    ContainerStore(
        temporary.toRealPath().resolve("store"),
        (ContainerPlatform.current() as Refinement.Refined).value,
    )
