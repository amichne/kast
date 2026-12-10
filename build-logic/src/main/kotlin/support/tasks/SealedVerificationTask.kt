package support.tasks

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.ConfigurableFileTree
import org.gradle.api.file.FileVisitDetails
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

/**
 * Runs a verification command in a sealed copy of its declared repository inputs, so its result is cacheable.
 *
 * The copy lives outside the repository and holds only [sealedInputs]. A command that reads an undeclared repository
 * file finds nothing there and fails, whichever process or language makes the read. A command that names the
 * repository by absolute path is refused before it starts. Host tools, resolved through [executableFile],
 * [runtimeFiles] and `PATH`, stay outside the seal; [hostIdentity] and the environment carry them in the key.
 */
@CacheableTask
abstract class SealedVerificationTask @Inject constructor(
    private val execution: ExecOperations,
    objects: ObjectFactory,
) : DefaultTask() {
    /** Repository-relative inputs: a tree rooted at the repository, so each file is keyed by its repository path. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    val sealedInputs: ConfigurableFileTree = objects.fileTree().apply { exclude(TOOL_CACHES) }

    @get:InputFile @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val executableFile: RegularFileProperty
    @get:Input abstract val arguments: ListProperty<String>
    @get:Input abstract val environmentVariables: MapProperty<String, String>

    /** Search paths named relative to the sealed root, such as `PYTHONPATH`, joined with the host path separator. */
    @get:Input abstract val rootPathEnvironment: MapProperty<String, List<String>>
    @get:Input abstract val hostIdentity: MapProperty<String, String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val runtimeFiles: ConfigurableFileCollection
    @get:OutputFile abstract val reportFile: RegularFileProperty

    /** Present when the command consults Git ignore rules; the sealed root then becomes an empty work tree. */
    @get:Nested @get:Optional abstract val gitWorkTree: Property<SealedGitWorkTree>

    init {
        arguments.convention(emptyList())
        environmentVariables.convention(mapOf("LC_ALL" to "C"))
        rootPathEnvironment.convention(emptyMap())
        hostIdentity.convention(listOf("os.name", "os.arch", "os.version").associateWith(System::getProperty))
    }

    @TaskAction
    fun examine() {
        val repository = sealedInputs.dir.toPath()
        val root = Files.createTempDirectory("kast-sealed-verification-")
        try {
            val request = SealedCommandRequest(
                executableFile.get().asFile, arguments.get(), environmentVariables.get(), rootPathEnvironment.get(),
            )
            when (val admission = SealedCommandPolicy.admit(repository, root, request)) {
                is SealedCommandAdmission.Admitted -> {
                    gitWorkTree.orNull?.initialize(admission.command, execution)
                    sealedInputs.visit { copyInto(root) }
                    execution.examine(admission.command, reportFile.get().asFile, path, logger)
                }
                is SealedCommandAdmission.Rejected ->
                    throw GradleException("$path refused: ${admission.failure} (${admission.subject})")
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private companion object {
        /** Interpreter and test-runner caches that tools write beside sources; never evidence. */
        val TOOL_CACHES = listOf("**/__pycache__/**", "**/.pytest_cache/**", "**/.ruff_cache/**", "**/.venv/**")

        fun FileVisitDetails.copyInto(root: Path) {
            val target = root.resolve(relativePath.pathString)
            when (isDirectory) {
                true -> Files.createDirectories(target)
                false -> Files.copy(file.toPath(), target, StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
    }
}

/**
 * Makes the sealed root a Git work tree with no history and no index, so ignore rules resolve as in the checkout.
 * Declare the ignore files the command consults as sealed inputs. User-level Git configuration stays a host input.
 */
abstract class SealedGitWorkTree {
    @get:InputFile @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val git: RegularFileProperty

    internal fun initialize(command: VerificationCommand, execution: ExecOperations) {
        execution.exec {
            executable(git.get().asFile)
            args("init", "--quiet", command.workingDirectory.absolutePath)
            setEnvironment(command.environment)
        }
    }
}

/** The command as configured, before the sealed root exists. */
internal class SealedCommandRequest(
    val executable: File,
    val arguments: List<String>,
    val environment: Map<String, String>,
    val rootPathEnvironment: Map<String, List<String>>,
)

internal enum class SealedCommandFailure {
    /** The temporary root resolved inside the repository, where upward searches would find unsealed files. */
    ROOT_INSIDE_REPOSITORY,

    /** The executable lives in the repository; it must be a sealed input named by a relative argument. */
    REPOSITORY_EXECUTABLE,

    /** An argument names the repository by absolute path. */
    REPOSITORY_PATH_IN_ARGUMENT,

    /** An environment value names the repository by absolute path. */
    REPOSITORY_PATH_IN_ENVIRONMENT,

    /** A root-relative search path is absolute or leaves the sealed root. */
    SEARCH_PATH_OUTSIDE_ROOT,
}

internal sealed interface SealedCommandAdmission {
    class Admitted(val command: VerificationCommand) : SealedCommandAdmission

    data class Rejected(val failure: SealedCommandFailure, val subject: String) : SealedCommandAdmission
}

/**
 * Removes [repository] and its descendants from a host search path such as `PATH`.
 *
 * A sealed command sees only its declared inputs, so a repository directory on the search path is unsealed source and
 * an absolute checkout path in the task key. Tools the command needs from the repository must be sealed inputs.
 */
fun sealedSearchPath(searchPath: String, repository: File): String {
    val root = repository.toPath().toAbsolutePath().normalize()
    return searchPath.split(File.pathSeparator)
        .filterNot { entry -> entry.isNotEmpty() && Path.of(entry).toAbsolutePath().normalize().startsWith(root) }
        .joinToString(File.pathSeparator)
}

internal object SealedCommandPolicy {
    fun admit(repository: Path, root: Path, request: SealedCommandRequest): SealedCommandAdmission {
        val repositorySpellings = spellings(repository)
        val rootReal = root.toRealPath()
        fun namesRepository(value: String) =
            value.split(File.pathSeparatorChar, '=', ' ').any { token ->
                repositorySpellings.any { "$token${File.separator}".contains(it) }
            }
        val checks: List<() -> SealedCommandAdmission.Rejected?> = listOf(
            {
                rootReal.takeIf { namesRepository(it.toString()) }?.let {
                    SealedCommandAdmission.Rejected(SealedCommandFailure.ROOT_INSIDE_REPOSITORY, it.toString())
                }
            },
            {
                request.executable.takeIf { namesRepository(it.absolutePath) }?.let {
                    SealedCommandAdmission.Rejected(SealedCommandFailure.REPOSITORY_EXECUTABLE, it.name)
                }
            },
            {
                request.arguments.firstOrNull(::namesRepository)?.let {
                    SealedCommandAdmission.Rejected(SealedCommandFailure.REPOSITORY_PATH_IN_ARGUMENT, it)
                }
            },
            {
                request.environment.entries.firstOrNull { namesRepository(it.value) }?.let {
                    SealedCommandAdmission.Rejected(SealedCommandFailure.REPOSITORY_PATH_IN_ENVIRONMENT, it.key)
                }
            },
            {
                request.rootPathEnvironment.entries.firstOrNull { (_, paths) -> paths.any { escapes(rootReal, it) } }
                    ?.let { SealedCommandAdmission.Rejected(SealedCommandFailure.SEARCH_PATH_OUTSIDE_ROOT, it.key) }
            },
        )
        return checks.firstNotNullOfOrNull { it() } ?: SealedCommandAdmission.Admitted(command(rootReal, request))
    }

    private fun command(root: Path, request: SealedCommandRequest): VerificationCommand {
        val searchPaths = request.rootPathEnvironment.mapValues { (_, paths) ->
            paths.joinToString(File.pathSeparator) { root.resolve(it).normalize().toString() }
        }
        // Git stops its repository search at the root's parent rather than finding an enclosing checkout.
        val ceiling = mapOf("GIT_CEILING_DIRECTORIES" to root.parent.toString())
        return VerificationCommand(
            request.executable, request.arguments, root.toFile(), request.environment + searchPaths + ceiling,
        )
    }

    private fun escapes(root: Path, relative: String): Boolean {
        val path = Path.of(relative)
        return path.isAbsolute || !root.resolve(path).normalize().startsWith(root)
    }

    /** The given and resolved spellings, with a trailing separator so a sibling with a longer name never matches. */
    private fun spellings(path: Path): Set<String> =
        setOf(path.toAbsolutePath().normalize(), path.toRealPath()).map { "$it${File.separator}" }.toSet()
}
