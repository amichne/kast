package io.github.amichne.kast.runtime.hosted.workspace

import java.nio.file.Path
import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagedGradleTrustStoreTest {
    private val buildProperties = Path.of("/work/repo/gradle.properties")
    private val homeProperties = Path.of("/gradle-home/gradle.properties")
    private val debian = Path.of("/etc/ssl/certs/java/cacerts")
    private val fedora = Path.of("/etc/pki/java/cacerts")

    private fun select(files: Map<Path, Properties?>, stores: Set<Path>): ManagedGradleTrustStore =
        managedGradleTrustStore(
            listOf(buildProperties, homeProperties),
            listOf(debian, fedora),
            isFile = { it in files || it in stores },
            read = { path -> if (path in files) files.getValue(path) else error("unexpected read of $path") },
        )

    private fun properties(vararg entries: Pair<String, String>) =
        Properties().apply { entries.forEach { (key, value) -> setProperty(key, value) } }

    @Test
    fun `the first OS trust store passes when no properties file names one`() {
        assertEquals(ManagedGradleTrustStore.System(debian), select(emptyMap(), setOf(debian, fedora)))
        assertEquals(ManagedGradleTrustStore.System(fedora), select(emptyMap(), setOf(fedora)))
        assertEquals(
            ManagedGradleTrustStore.System(debian),
            select(mapOf(homeProperties to properties("org.gradle.jvmargs" to "-Xmx2g")), setOf(debian)),
        )
    }

    @Test
    fun `a trust store in the build or the Gradle home stays in charge`() {
        assertEquals(
            ManagedGradleTrustStore.Declared,
            select(mapOf(buildProperties to properties("systemProp.javax.net.ssl.trustStore" to "/x")), setOf(debian)),
        )
        assertEquals(
            ManagedGradleTrustStore.Declared,
            select(
                mapOf(homeProperties to properties("org.gradle.jvmargs" to "-Xmx2g -Djavax.net.ssl.trustStore=/x")),
                setOf(debian),
            ),
        )
    }

    @Test
    fun `an unreadable properties file passes no trust store`() {
        assertEquals(ManagedGradleTrustStore.Undetermined, select(mapOf(homeProperties to null), setOf(debian)))
    }

    @Test
    fun `no OS trust store, or one whose path holds whitespace, passes none`() {
        assertEquals(ManagedGradleTrustStore.Absent, select(emptyMap(), emptySet()))
        val spaced = Path.of("/etc/my certs/cacerts")
        assertEquals(
            ManagedGradleTrustStore.Absent,
            managedGradleTrustStore(
                emptyList(),
                listOf(spaced),
                isFile = { it == spaced },
                read = { error("no read") },
            ),
        )
    }

    @Test
    fun `only a system trust store adds an argument after the fixed import arguments`() {
        assertEquals(
            "-Dorg.gradle.isolated-projects=false -Didea.gradle.download.sources.force=false " +
                "-Pandroid.injected.build.model.v2=true " +
                "-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts",
            managedGradleImportArguments(ManagedGradleTrustStore.System(debian)),
        )
        listOf(ManagedGradleTrustStore.Declared, ManagedGradleTrustStore.Undetermined, ManagedGradleTrustStore.Absent)
            .forEach { assertEquals(MANAGED_GRADLE_IMPORT_ARGUMENTS, managedGradleImportArguments(it)) }
    }
}
