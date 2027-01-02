package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import io.github.amichne.kast.runtime.hosted.isWithin
import io.github.amichne.kast.runtime.hosted.lifecycle.INIT_SCRIPT_KTS
import io.github.amichne.kast.runtime.hosted.lifecycle.gradleHome
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import org.jetbrains.plugins.gradle.service.project.GradleAutoImportAware
import org.jetbrains.plugins.gradle.service.project.GradleAutoReloadSettingsCollector
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings

/**
 * The files that the imported Gradle model depends on, as system-independent VFS paths. [files] need not exist: Gradle
 * reads each one as soon as somebody creates it. Build scripts have free names, so [isBuildCode] knows them by the
 * ending, and the source of build logic is every file in its place. [directories] can get new files that are inputs. Of
 * a file that [isListed] accepts, only the name is an input.
 */
internal class GradleModelInputs(
    val paths: List<Path>,
    val directories: Set<Path> = emptySet(),
    val isListed: (String) -> Boolean = { false },
    val isBuildCode: (String) -> Boolean = { false },
) {
    private val byFile = paths.associateBy { FileUtil.toSystemIndependentName(it.normalize().toString()) }

    val files: Set<String>
        get() = byFile.keys

    private val filesByPlace =
        files
            .flatMap { file ->
                generateSequence(file) { it.substringBeforeLast('/', "").ifEmpty { null } }.map { it to file }
            }
            .groupBy({ it.first }, { it.second })

    /**
     * The files that an event for [path] can be about: the file itself, or each one below the directory. The IDE
     * reports a created, moved or deleted directory once and does not name the files in it.
     */
    fun at(path: String): List<String> = filesByPlace[path].orEmpty()

    fun affectedBy(path: String): Boolean = path in filesByPlace || isBuildCode(path)

    /** The refresh of the workspace does not cover these files, such as `gradle.properties` in the Gradle home. */
    fun outside(root: CanonicalWorkspaceRoot): List<Path> =
        (byFile.values + directories).filterNot {
            FileUtil.toSystemIndependentName(it.normalize().toString()).isWithin(root)
        }

    companion object {
        fun of(project: Project, root: CanonicalWorkspaceRoot): GradleModelInputs {
            // Without a registered Gradle integration there is no linked build and no Gradle model input.
            if (ExternalSystemApiUtil.getManager(IntellijWorkspaceRefreshPort.GRADLE) == null)
                return GradleModelInputs(emptyList())
            val build =
                GradleSettings.getInstance(project).getLinkedProjectSettings(root.value)
                    ?: return GradleModelInputs(emptyList())
            // The collector of the build scripts lists each module directory on the disk; [isBuildCode] needs none.
            val platform =
                GradleAutoReloadSettingsCollector.EP_NAME.extensionList
                    .filterNot { it is GradleAutoImportAware.GradleScriptCollector }
                    .flatMap { it.collectSettingsFiles(project, build) }
            val scripts = GradleAutoImportAware()
            val home = gradleHome(project)
            // Null before the first import, which finds a change of build logic itself when it ends.
            val logic by lazy { ImportedBuildLogic.of(project, root, home) }
            return GradleModelInputs(
                paths = platform + conventionalGradleInputs(build, home) + project.watchedBuildSettings.files,
                directories = project.watchedBuildSettings.directories,
                isListed = { logic?.lists(it) == true },
            ) { path ->
                (path.isWithin(root) &&
                    scripts.getAffectedExternalProjectPath(path, project)?.isWithin(root) == true) ||
                    logic?.holds(path) == true
            }
        }
    }
}

private val WATCHED_BUILD_SETTINGS = Key.create<BuildLogicSettings>("kast.gradle.build-settings")

/** The build logic outside the source roots that the last import or comparison found. A refresh looks at each path. */
internal var Project.watchedBuildSettings: BuildLogicSettings
    get() = getUserData(WATCHED_BUILD_SETTINGS) ?: BuildLogicSettings()
    set(settings) = putUserData(WATCHED_BUILD_SETTINGS, settings)

/**
 * Gives the platform the inputs that it does not list itself, so that it saves their checksums with the imported model.
 * A Host that starts later can then see that one of them changed.
 */
internal class ConventionalGradleInputs : GradleAutoReloadSettingsCollector {
    override fun collectSettingsFiles(project: Project, projectSettings: GradleProjectSettings): List<Path> =
        conventionalGradleInputs(projectSettings, gradleHome(project))
}

/**
 * The platform lists `gradle.properties` of the root project only, and a version catalog only if the last import saw
 * it. Gradle reads the properties and the lock files of each project and the catalog of the build by convention. The
 * Android plugin reads the place of the SDK from `local.properties`. In the Gradle home, the platform lists
 * `init.gradle` and not its Kotlin form.
 */
internal fun conventionalGradleInputs(build: GradleProjectSettings, gradleHome: Path): List<Path> =
    build.modules.mapNotNull(String::toNioPathOrNull).flatMap { directory ->
        CONVENTIONAL_INPUTS.map(directory::resolve)
    } + listOf(gradleHome.resolve(INIT_SCRIPT_KTS))

internal val CONVENTIONAL_INPUTS =
    listOf(
        "gradle.properties",
        "local.properties",
        "gradle/libs.versions.toml",
        "gradle.lockfile",
        "buildscript-gradle.lockfile",
        "settings-gradle.lockfile",
    )

/**
 * Compares these inputs with the disk. Runs off the EDT and outside a read action. The watcher does not report the ones
 * outside the workspace, and an unchanged or absent file costs one look at the disk.
 */
internal fun refreshModelInputs(files: Collection<Path>) {
    if (files.isNotEmpty())
        RefreshQueue.getInstance().refreshPaths(async = false, recursive = false, finishRunnable = null, paths = files)
}
