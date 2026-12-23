package io.github.amichne.kast.coordinator

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CoordinatorServiceJavaRuntimeTest {
    @Test
    fun `missing selected IDE rejects rather than using ambient Java or the current JVM`(@TempDir temporary: Path) {
        val fixture = fixture(temporary)
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE
            ),
            CoordinatorServiceLaunchCommand.resolveCoordinator(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("JAVA_HOME" to "\u0000"),
            ),
        )
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE
            ),
            CoordinatorServiceLaunchCommand.resolveCoordinator(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("JAVA_HOME" to System.getProperty("java.home")),
            ),
        )
    }

    @Test
    fun `installed IDE selection fixes service Java identity across caller runtimes`(@TempDir temporary: Path) {
        val fixture = fixture(temporary)
        val idea = Files.createDirectories(temporary.resolve("IDEA With Spaces.app/Contents")).toRealPath()
        val javaHome = Files.createDirectories(idea.resolve("jbr/Contents/Home"))
        executable(Files.createDirectories(javaHome.resolve("bin")).resolve("java"))
        val otherJava = Files.createDirectories(temporary.resolve("other-java"))
        executable(Files.createDirectories(otherJava.resolve("bin")).resolve("java"))
        val environment =
            fixture.environment +
                mapOf("KAST_INSTALL_IDEA_HOME" to idea.toString(), "JAVA_HOME" to otherJava.toString())

        for (version in listOf("21", "21.0.1", "24.0.2", "25.0.1")) {
            Files.writeString(javaHome.resolve("release"), "JAVA_VERSION=\"$version\"\n")
            val selected =
                CoordinatorServiceLaunchCommand.resolveCoordinator(fixture.kast, fixture.userHome, environment)
                    as CoordinatorServiceLaunchCommandResolution.Resolved
            assertEquals(javaHome.toRealPath(), selected.command.javaHome)
            assertEquals(javaHome.resolve("bin/java").toRealPath(), selected.command.javaExecutable)
        }

        Files.delete(javaHome.resolve("bin/java"))
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE
            ),
            CoordinatorServiceLaunchCommand.resolveCoordinator(fixture.kast, fixture.userHome, environment),
        )
    }

    @Test
    fun `incompatible selected JBR does not fall back to valid ambient Java`(@TempDir temporary: Path) {
        val fixture = fixture(temporary)
        val selected = selectedCoordinatorJbr(temporary)
        val javaHome = Path.of(selected.second).resolve("jbr/Contents/Home")
        val environment = fixture.environment + selected + ("JAVA_HOME" to System.getProperty("java.home"))
        for (release in
            listOf(
                "JAVA_VERSION=\"17.0.1\"\n",
                "JAVA_VERSION=\"20.0.2\"\n",
                "JAVA_VERSION=\"bad\"\n",
                "JAVA_VERSION=\"25\"\nJAVA_VERSION=\"24\"\n",
                "JAVA_VERSION=\"25.0.2\n",
                "JAVA_VERSION=\"25\"trailing\n",
                "JAVA_VERSION=\"25\"\nJAVA_VERSION=invalid\n",
                "JAVA_VERSION=invalid\nJAVA_VERSION=\"25\"\n",
            )) {
            Files.writeString(javaHome.resolve("release"), release)
            assertEquals(
                CoordinatorServiceLaunchCommandResolution.Rejected(
                    PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE
                ),
                CoordinatorServiceLaunchCommand.resolveCoordinator(fixture.kast, fixture.userHome, environment),
            )
        }
        Files.delete(javaHome.resolve("release"))
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE
            ),
            CoordinatorServiceLaunchCommand.resolveCoordinator(fixture.kast, fixture.userHome, environment),
        )
    }

    @Test
    fun `owned launch receipt runtime override retains precedence and compatibility proof`(@TempDir temporary: Path) {
        val fixture = fixture(temporary)
        val selected = selectedCoordinatorJbr(temporary)
        val runtime = Files.createDirectories(temporary.resolve("recorded-runtime"))
        executable(Files.createDirectories(runtime.resolve("bin")).resolve("java"))
        Files.writeString(runtime.resolve("release"), "JAVA_VERSION=\"21.0.2\"\n")
        val environment = fixture.environment + selected
        val result =
            CoordinatorServiceLaunchCommand.resolve(
                kastCandidate = fixture.kast,
                userHomeCandidate = fixture.userHome,
                environment = environment,
                javaHomeCandidate = runtime,
            )
        assertEquals(
            runtime.toRealPath(),
            (result as CoordinatorServiceLaunchCommandResolution.Resolved).command.javaHome,
        )
        Files.writeString(runtime.resolve("release"), "JAVA_VERSION=\"20\"\n")
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE
            ),
            CoordinatorServiceLaunchCommand.resolve(
                kastCandidate = fixture.kast,
                userHomeCandidate = fixture.userHome,
                environment = environment,
                javaHomeCandidate = runtime,
            ),
        )
    }

    private fun fixture(root: Path): Fixture {
        val product = Files.createDirectories(root.resolve("product")).toRealPath()
        val kast = executable(Files.createDirectories(product.resolve("bin")).resolve("kast"))
        val userHome = Files.createDirectories(root.resolve("home")).toRealPath()
        return Fixture(kast, userHome, mapOf("PATH" to "/usr/bin:/bin"))
    }

    private fun executable(path: Path): Path {
        Files.writeString(path, "#!/bin/sh\nexit 0\n")
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        return path
    }

    private data class Fixture(val kast: Path, val userHome: Path, val environment: Map<String, String>)
}
