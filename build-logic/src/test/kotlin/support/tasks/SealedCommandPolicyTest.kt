package support.tasks

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SealedCommandPolicyTest {
    @TempDir lateinit var scratch: Path

    private val repository by lazy { Files.createDirectories(scratch.resolve("repo")) }
    private val root by lazy { Files.createDirectories(scratch.resolve("seal")) }
    private val python = File("/usr/bin/python3")

    private fun request(
        executable: File = python,
        arguments: List<String> = listOf("packaging/tests/test.py"),
        environment: Map<String, String> = mapOf("PATH" to "/usr/bin${File.pathSeparator}/bin"),
        rootPathEnvironment: Map<String, List<String>> = emptyMap(),
    ) = SealedCommandRequest(executable, arguments, environment, rootPathEnvironment)

    private fun rejected(failure: SealedCommandFailure, subject: String) = SealedCommandAdmission.Rejected(failure, subject)

    @Test
    fun `an admitted command runs in the sealed root with resolved search paths and a Git ceiling`() {
        val admission = SealedCommandPolicy.admit(
            repository, root, request(rootPathEnvironment = mapOf("PYTHONPATH" to listOf("packaging", "packaging/tests"))),
        )
        val command = assertInstanceOf(SealedCommandAdmission.Admitted::class.java, admission).command
        val sealed = root.toRealPath()
        assertEquals(sealed.toFile(), command.workingDirectory)
        assertEquals(listOf("packaging/tests/test.py"), command.arguments)
        assertEquals(
            mapOf(
                "PATH" to "/usr/bin${File.pathSeparator}/bin",
                "PYTHONPATH" to "${sealed.resolve("packaging")}${File.pathSeparator}${sealed.resolve("packaging/tests")}",
                "GIT_CEILING_DIRECTORIES" to sealed.parent.toString(),
            ),
            command.environment,
        )
    }

    @Test
    fun `a root inside the repository is refused`() {
        val nested = Files.createDirectories(repository.resolve("build/tmp/seal"))
        assertEquals(
            rejected(SealedCommandFailure.ROOT_INSIDE_REPOSITORY, nested.toRealPath().toString()),
            SealedCommandPolicy.admit(repository, nested, request()),
        )
    }

    @Test
    fun `an executable inside the repository is refused`() {
        val script = repository.resolve("bin/tool").toFile()
        assertEquals(
            rejected(SealedCommandFailure.REPOSITORY_EXECUTABLE, "tool"),
            SealedCommandPolicy.admit(repository, root, request(executable = script)),
        )
    }

    @Test
    fun `an argument naming the repository is refused, including as an option value`() {
        val option = "--catalog=$repository/build/catalog.json"
        assertEquals(
            rejected(SealedCommandFailure.REPOSITORY_PATH_IN_ARGUMENT, option),
            SealedCommandPolicy.admit(repository, root, request(arguments = listOf("run", option))),
        )
        assertEquals(
            rejected(SealedCommandFailure.REPOSITORY_PATH_IN_ARGUMENT, repository.toString()),
            SealedCommandPolicy.admit(repository, root, request(arguments = listOf(repository.toString()))),
        )
    }

    @Test
    fun `an environment entry naming the repository is refused`() {
        val path = "/usr/bin${File.pathSeparator}$repository/bin"
        assertEquals(
            rejected(SealedCommandFailure.REPOSITORY_PATH_IN_ENVIRONMENT, "PATH"),
            SealedCommandPolicy.admit(repository, root, request(environment = mapOf("PATH" to path))),
        )
    }

    @Test
    fun `a sibling whose name extends the repository name is not the repository`() {
        val sibling = Files.createDirectories(scratch.resolve("repo-other"))
        val admission = SealedCommandPolicy.admit(
            repository, root, request(arguments = listOf("$sibling/file"), environment = mapOf("PATH" to "$sibling/bin")),
        )
        assertInstanceOf(SealedCommandAdmission.Admitted::class.java, admission)
    }

    @Test
    fun `a search path that leaves the sealed root is refused`() {
        listOf("../outside", "/usr/lib/python3").forEach { escape ->
            assertEquals(
                rejected(SealedCommandFailure.SEARCH_PATH_OUTSIDE_ROOT, "PYTHONPATH"),
                SealedCommandPolicy.admit(
                    repository, root, request(rootPathEnvironment = mapOf("PYTHONPATH" to listOf("packaging", escape))),
                ),
            )
        }
    }

    @Test
    fun `the sealed search path drops the repository and its descendants and keeps every other entry in order`() {
        val separator = File.pathSeparator
        val supplied = listOf("$repository/bin", "/usr/bin", "$scratch/repo-other/bin", repository.toString(), "/bin")
        assertEquals(
            listOf("/usr/bin", "$scratch/repo-other/bin", "/bin").joinToString(separator),
            sealedSearchPath(supplied.joinToString(separator), repository.toFile()),
        )
    }
}
