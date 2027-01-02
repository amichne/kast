package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import io.github.amichne.kast.distribution.contract.gradle.UncomparedNames
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import org.jetbrains.plugins.gradle.util.isBuildSrcModule
import org.jetbrains.plugins.gradle.util.isIncludedBuild

/** One value per set of build logic files: their paths relative to the workspace root, and their content. */
@JvmInline internal value class BuildLogicDigest(val sha256: String)

/** The build logic on the disk, with the time of the last change of a file or a source directory of it. */
internal data class BuildLogicReading(val digest: BuildLogicDigest, val lastChange: FileTime, val files: Set<Path>)

/** Build logic that no source root holds. A new file can appear in each of [directories]. */
internal data class BuildLogicSettings(val files: Set<Path> = emptySet(), val directories: Set<Path> = emptySet())

/** The main source roots of the build logic, and the [outputs] of each project, where nothing counts. */
internal data class BuildLogicRoots(val sources: Set<Path> = emptySet(), val outputs: Set<Path> = emptySet())

/** Why the build logic on the disk cannot decide whether a model is current. */
internal enum class BuildLogicFailure {
    CHANGED_DURING_READ,
    UNREADABLE,
}

/**
 * The files that decide the Gradle model and that IntelliJ's project tracker does not list:
 * - the main source and resource roots of `buildSrc` and of each included build, wherever they lie
 * - the conventional inputs and the `gradle` directory of those projects, and the `gradle` directory of the workspace
 * - every script below the workspace outside the [tracked] directories, which `apply(from = …)` can read
 * - the `init.d` scripts of the Gradle home
 * - each other place in the checkout that the build read, by [checkout]. Without a record, the whole checkout
 *
 * An included build can also supply only libraries. The model does not tell the two apart, so each one counts.
 */
internal class ImportedBuildLogic(
    val root: CanonicalWorkspaceRoot,
    gradleHome: Path,
    private val projects: Set<Path>,
    /** The directories of the other projects. The tracker compares the scripts in each one, without their comments. */
    private val tracked: Set<Path> = emptySet(),
    private val roots: BuildLogicRoots = BuildLogicRoots(),
    private val checkout: CheckoutReads = CheckoutReads(ImportedCheckout(gradleHome.fileSystem.getPath(root.value))),
) {
    private val other = checkout.inputs
    private val workspace = gradleHome.fileSystem.getPath(root.value)
    private val initScripts = gradleHome.resolve("init.d")
    // A path is an iterable of its names, so `plus` would add those.
    private val settings = projects.plusElement(workspace).map { it.resolve("gradle") }

    /** A new file in one of these directories counts, and no refresh of the sources reaches them. */
    val settingsDirectories = settings.plusElement(initScripts)
    val sourceDirectories: Set<Path>
        get() = roots.sources

    private val places = settingsDirectories + roots.sources

    /** The places of [observed] that decide the model and that the tracker of the IDE does not compare. */
    fun reads(observed: ObservedReads): BuildReads =
        observed.below(checkout.files.top) { file ->
            checkout.files.isInput(file) &&
                !(file.parent in tracked && isTracked(file)) &&
                // The compilation of build logic reads these, and each one counts already.
                !(CheckoutWalk.isSource(file) && roots.sources.any(file::startsWith))
        }

    /** Compares what the import found at each of [reads] with the disk. The digest has no time for these facts. */
    fun afterImport(observed: ObservedReads): PlacesAfterImport = other.compare(observed)

    private fun isTracked(file: Path): Boolean =
        BuildLogicWalk.isScript(file) || CONVENTIONAL_INPUTS.any { file.parent.resolve(it) == file }

    /** Whether an event for [path] can change the model. The event for a directory does not name the files in it. */
    fun holds(path: String): Boolean {
        val file = workspace.fileSystem.getPath(path)
        if (projects.any { project -> CONVENTIONAL_INPUTS.any { project.resolve(it) == file } }) return true
        if (places.any { it.startsWith(file) } || other.holds(file)) return true
        return places.any { place ->
            file.startsWith(place) && generateSequence(file) { it.parent }.takeWhile { it != place }.none(::isOutput)
        }
    }

    /** Whether a new, a removed or a renamed [path] can change the model, and a change of its text can not. */
    fun lists(path: String): Boolean = other.lists(workspace.fileSystem.getPath(path))

    /**
     * The files outside the source roots. A refresh of the sources does not reach them, so a running Host has to look
     * at each one.
     */
    fun settings(): Refinement<BuildLogicSettings, BuildLogicFailure> = onDisk { walk ->
        walkSettings(walk)
        val watched = other.watched()
        BuildLogicSettings(walk.found + watched.files, walk.directories + watched.directories)
    }

    /** Reads every file. */
    fun read(): Refinement<BuildLogicReading, BuildLogicFailure> = onDisk { walk ->
        walkSettings(walk)
        roots.sources.forEach(walk::sources)
        walk.found.addAll(other.contents())
        walk.read(other.facts()) { file ->
            if (file.startsWith(initScripts)) "init.d/${initScripts.relativize(file)}"
            else "./${workspace.relativize(file)}"
        }
    }

    private fun <Value : Any> onDisk(look: (BuildLogicWalk) -> Value): Refinement<Value, BuildLogicFailure> =
        try {
            Refinement.Refined(look(BuildLogicWalk(::isOutput)))
        } catch (unfit: CheckoutUnfit) {
            Refinement.Rejected(
                if (unfit.failure == CheckoutFailure.CHANGED_DURING_READ) BuildLogicFailure.CHANGED_DURING_READ
                else BuildLogicFailure.UNREADABLE
            )
        } catch (_: NoSuchFileException) {
            Refinement.Rejected(BuildLogicFailure.CHANGED_DURING_READ)
        } catch (_: IOException) {
            Refinement.Rejected(BuildLogicFailure.UNREADABLE)
        } catch (_: UnsupportedOperationException) {
            // Without the time of the last change, no content can be tied to an import.
            Refinement.Rejected(BuildLogicFailure.UNREADABLE)
        }

    /** Whether one of these [files], which were build logic, is gone. No file that is left shows its time. */
    fun lostOne(files: Set<Path>): Boolean = files.any { file ->
        !Files.exists(file) &&
            generateSequence(file.parent) { it.parent }.takeWhile { it.startsWith(workspace) }.none(::isOutput)
    }

    private fun walkSettings(walk: BuildLogicWalk) {
        walk.scripts(workspace, tracked)
        settings.forEach(walk::settings)
        walk.sources(initScripts)
        for (project in projects) CONVENTIONAL_INPUTS.map(project::resolve).filterTo(walk.found, Files::isRegularFile)
    }

    private fun isOutput(path: Path): Boolean =
        path in roots.outputs || path.fileName?.toString() in UncomparedNames.TOOL_DIRECTORIES

    companion object {
        /** Only the places that need no model: the scripts, the `gradle` directory and the `init.d` scripts. */
        fun withoutModel(root: CanonicalWorkspaceRoot, gradleHome: Path) =
            ImportedBuildLogic(root, gradleHome, projects = emptySet())

        /** Null before the first import. */
        fun of(project: Project, root: CanonicalWorkspaceRoot, gradleHome: Path): ImportedBuildLogic? =
            ProjectDataManager.getInstance()
                .getExternalProjectData(project, IntellijWorkspaceRefreshPort.GRADLE, root.value)
                ?.externalProjectStructure
                ?.let { of(structure = it, root = root, gradleHome = gradleHome, reads = project.importedBuildReads) }

        fun of(
            structure: DataNode<ProjectData>,
            root: CanonicalWorkspaceRoot,
            gradleHome: Path,
            reads: BuildReads = BuildReads.NONE,
        ): ImportedBuildLogic {
            fun path(name: String) = gradleHome.fileSystem.getPath(name).normalize()
            fun DataNode<ModuleData>.content(vararg types: ExternalSystemSourceType) =
                ExternalSystemApiUtil.findAllRecursively(this, ProjectKeys.CONTENT_ROOT).flatMap { content ->
                    types.flatMap { content.data.getPaths(it) }.map { path(it.path) }
                }
            val modules = ExternalSystemApiUtil.getChildren(structure, ProjectKeys.MODULE)
            val (logic, others) = modules.partition { it.data.isBuildSrcModule() || it.data.isIncludedBuild }
            return ImportedBuildLogic(
                root = root,
                gradleHome = gradleHome,
                projects = logic.mapTo(HashSet()) { path(it.data.linkedExternalProjectPath) },
                tracked = others.mapTo(HashSet()) { path(it.data.linkedExternalProjectPath) },
                roots =
                    BuildLogicRoots(
                        sources =
                            logic.flatMapTo(HashSet()) { module ->
                                // The build writes a source root in its own output, from the other files. Only the
                                // module
                                // knows its output: another one can hide this whole build from the IDE.
                                val output = module.content(ExternalSystemSourceType.EXCLUDED)
                                module
                                    .content(ExternalSystemSourceType.SOURCE, ExternalSystemSourceType.RESOURCE)
                                    .filterNot { source -> output.any(source::startsWith) }
                            },
                        outputs = modules.flatMapTo(HashSet()) { it.content(ExternalSystemSourceType.EXCLUDED) },
                    ),
                checkout = CheckoutReads(ImportedCheckout.of(structure, root, gradleHome), reads),
            )
        }
    }
}
