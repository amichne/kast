package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.externalSystem.MavenRepositoryData
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.project.repository.ProjectRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.UrlRepositoryData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import io.github.amichne.kast.distribution.contract.gradle.PrivateModelContent
import io.github.amichne.kast.distribution.contract.gradle.UncomparedNames
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/** Why nothing shows which checkout an import read. */
internal enum class CheckoutFailure {
    CHANGED_DURING_READ,
    UNREADABLE,

    /** A link leads out of the checkout, and a build can read what it names. */
    LINK_LEAVES_CHECKOUT,

    /** An included build lies outside the checkout. */
    BUILD_OUTSIDE_CHECKOUT,
    TOO_LARGE,
}

/** The files of one checkout by their paths below its top directory. */
internal class CheckoutReading(
    val entries: Map<String, CheckoutEntry>,
    /** One value for the names and contents of [entries]. */
    val digest: String,
    /** The directories that this reading took for build output without a model that says so. */
    val assumed: Set<Path>,
)

/**
 * Every file that a Gradle build can read in the checkout around [root], so that a model of another machine is used
 * only for the same files. A build script can read any file, and Gradle does not tell the IDE which one it read.
 *
 * Kotlin and Java source does not count, because the IDE reads it itself. The directories that hold it do. Build output
 * does not count either: [outputs] of the model, and the directories of Gradle, Kotlin, Git, Python and the IDE.
 */
internal class ImportedCheckout(
    val root: Path,
    private val outputs: Set<Path> = emptySet(),
    /** The directories of the builds that the model has. */
    private val builds: Set<Path> = emptySet(),
    private val sourceRoots: Set<Path> = emptySet(),
    val privateContent: PrivateModelContent = PrivateModelContent.NONE,
) {
    /** A build script can read a file above the Gradle root also. */
    val top: Path =
        generateSequence(root) { it.parent }.firstOrNull { Files.exists(it.resolve(".git"), NOFOLLOW_LINKS) } ?: root
    private val place = top.relativize(root).toString()

    /** Whether a change of [path] can change this reading. */
    fun counts(path: Path): Boolean = countsByName(path) && !CheckoutWalk.isSource(path)

    /** Whether the name of [path] in a listing can decide the model. For a build that lists source, each name can. */
    fun countsByName(path: Path): Boolean = path.startsWith(top) && !isOutput(path) && path.fileName?.toString() != GIT

    fun read(): Refinement<CheckoutReading, CheckoutFailure> =
        if (!builds.all { it.startsWith(top) }) Refinement.Rejected(CheckoutFailure.BUILD_OUTSIDE_CHECKOUT)
        else {
            val assumed = mutableSetOf<Path>()
            onDisk(skips = { isAssumedOutput(it) && assumed.add(it) }) { walk ->
                val entries = walk.read() + (ROOT to CheckoutEntry.untimed(place))
                CheckoutReading(entries, walk.digest(entries), assumed)
            }
        }

    /**
     * Whether nothing changed between the two readings. A file with an equal text and another time can have had a third
     * text while the import read it.
     */
    fun unchanged(before: CheckoutReading, after: CheckoutReading): Boolean =
        before.assumed.all(::isOutput) &&
            after.entries == before.entries.filterKeys { it in after.entries || !isOutput(top.resolve(it)) }

    /** The source roots in build output that hold source now, by their paths below the top of the checkout. */
    fun generatedSources(): Refinement<List<String>, CheckoutFailure> =
        onDisk(skips = { false }) { walk ->
            sourceRoots
                .filter { it.startsWith(top) && isOutput(it) && walk.holdsSource(it) }
                .map { top.relativize(it).toString() }
                .sorted()
        }

    private fun <Value : Any> onDisk(
        skips: (Path) -> Boolean,
        look: (CheckoutWalk) -> Value,
    ): Refinement<Value, CheckoutFailure> =
        try {
            val worktrees = BuildLogicWalk { false }
            val walk = CheckoutWalk(top) { isOutputDirectory(it) || worktrees.isLinkedWorktree(it) || skips(it) }
            Refinement.Refined(look(walk))
        } catch (unfit: CheckoutUnfit) {
            Refinement.Rejected(unfit.failure)
        } catch (_: NoSuchFileException) {
            Refinement.Rejected(CheckoutFailure.CHANGED_DURING_READ)
        } catch (_: IOException) {
            Refinement.Rejected(CheckoutFailure.UNREADABLE)
        } catch (_: UnsupportedOperationException) {
            Refinement.Rejected(CheckoutFailure.UNREADABLE)
        }

    private fun isOutput(path: Path): Boolean =
        generateSequence(path) { it.parent }.takeWhile { it != top }.any(::isOutputDirectory)

    private fun isOutputDirectory(path: Path): Boolean =
        path in outputs || path.fileName?.toString() in UncomparedNames.TOOL_DIRECTORIES

    /**
     * The first reading before an import has no model, and the output of a large build does not fit into its limits. It
     * counts only when the model of the import confirms each such directory.
     */
    private fun isAssumedOutput(path: Path): Boolean =
        builds.isEmpty() &&
            path.fileName.toString() == BUILD &&
            BUILD_SCRIPTS.any { Files.isRegularFile(path.resolveSibling(it)) }

    companion object {
        private const val ROOT = "/"
        private const val GIT = ".git"
        private const val BUILD = UncomparedNames.BUILD_DIRECTORY
        private val BUILD_SCRIPTS = listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")

        fun of(structure: DataNode<ProjectData>, root: CanonicalWorkspaceRoot, gradleHome: Path): ImportedCheckout {
            fun path(name: String) = gradleHome.fileSystem.getPath(name).normalize()
            val modules = ExternalSystemApiUtil.getChildren(structure, ProjectKeys.MODULE)
            val contents = modules.flatMap {
                ExternalSystemApiUtil.findAllRecursively(it, ProjectKeys.CONTENT_ROOT).map { content -> content.data }
            }
            fun places(types: List<ExternalSystemSourceType>) =
                contents.flatMapTo(HashSet()) { content ->
                    types.flatMap(content::getPaths).map { path(it.path) }
                }
            return ImportedCheckout(
                root = path(root.value),
                // A project can exclude any directory from the IDE, and a script can still read it.
                outputs =
                    places(listOf(ExternalSystemSourceType.EXCLUDED)).filterTo(HashSet()) {
                        it.fileName?.toString() == BUILD
                    },
                builds = modules.mapTo(HashSet()) { path(it.data.linkedExternalProjectPath) },
                sourceRoots = places(ExternalSystemSourceType.entries.filterNot { it.isExcluded || it.isResource }),
                privateContent = privateContent(structure),
            )
        }

        /** A user name, password or query in an address can be a secret. The model has it as the build declares it. */
        private fun privateContent(structure: DataNode<ProjectData>): PrivateModelContent {
            val addresses =
                ExternalSystemApiUtil.findAllRecursively(structure, MavenRepositoryData.KEY).map { it.data.url } +
                    ExternalSystemApiUtil.findAllRecursively(structure, ProjectRepositoryData.KEY).mapNotNull {
                        (it.data as? UrlRepositoryData)?.url
                    }
            val settings = ExternalSystemApiUtil.findAllRecursively(structure, ProjectKeys.CONFIGURATION)
            return when {
                addresses.any(PRIVATE_PART::containsMatchIn) -> PrivateModelContent.REPOSITORY_CREDENTIALS
                settings.any { it.data.find(RUN_CONFIGURATIONS) != null } -> PrivateModelContent.RUN_CONFIGURATIONS
                else -> PrivateModelContent.NONE
            }
        }

        private const val RUN_CONFIGURATIONS = "runConfigurations"
        private val PRIVATE_PART = Regex("://[^/]*@|[?]")
    }
}
