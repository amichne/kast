package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import java.io.File
import java.io.IOException
import java.nio.charset.MalformedInputException
import java.nio.file.DirectoryStream
import java.nio.file.FileSystemLoopException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet

/**
 * The only physical reads of this module: the names and the text of source that no import holds, so the IDE has no
 * index and no PSI for it.
 */
internal object UnreadSourceFiles {
    fun directory(root: ModelOwnedSourceRoot): Path = Path.of(root.sourceRoot.value)

    fun projectDirectory(project: CachedGradleProject): Path = project.project.projectDir.toPath()

    fun buildDirectory(project: CachedGradleProject): Path = project.project.buildDir.toPath()

    /** The directories `src/SOURCE_SET` of one Gradle project, in name order. */
    fun sourceSetDirectories(project: CachedGradleProject): List<Path> =
        childDirectories(projectDirectory(project).resolve("src"))

    /** The directories in [parent], in name order. */
    fun childDirectories(parent: Path): List<Path> =
        try {
            if (!Files.isDirectory(parent)) emptyList()
            else
                Files.newDirectoryStream(parent, DirectoryStream.Filter(Files::isDirectory)).use { children ->
                    children.sortedBy { it.fileName.toString() }
                }
        } catch (_: IOException) {
            emptyList()
        }

    /** Whether [directory] is a Gradle project of its own, also when the selected build does not include it. */
    fun isBuild(directory: Path): Boolean = GRADLE_SCRIPTS.any { Files.exists(directory.resolve(it)) }

    private val GRADLE_SCRIPTS = listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")

    /**
     * The [declared] directories of [project] that exist. A build declares many source directories that no project has.
     */
    fun existing(project: CachedGradleProject, declared: Set<File>): List<Path> =
        declared.map { project.build.path.resolve(it.path) }.filter(Files::isDirectory)

    /**
     * The submodules in the `.gitmodules` file of [repository] that are not checked out. Git writes `.git` in a
     * submodule that it checks out. A copy of a repository without its Git data has no such file, so a submodule with
     * source is present too.
     */
    fun absentSubmodules(repository: Path): List<Path> =
        submodules(repository)
            .map { repository.resolve(it).normalize() }
            .filter { !Files.exists(it.resolve(".git")) && below(it).isEmpty() }

    private fun submodules(repository: Path): List<String> {
        val modules = repository.resolve(".gitmodules")
        return if (Files.isRegularFile(modules)) submodulePaths(text(modules).orEmpty()) else emptyList()
    }

    /** Null when the text is not available: the file is gone, or it is not UTF-8. */
    fun text(file: Path): String? =
        try {
            Files.readString(file)
        } catch (_: MalformedInputException) {
            null
        } catch (_: IOException) {
            null
        }

    /** The files of [project] in a language that Kast has no compiler for. Call it in a read action. */
    fun inOtherLanguages(project: Project): List<Path> =
        SourceLanguage.entries
            .filterNot(SourceLanguage::declares)
            .flatMap { FilenameIndex.getAllFilesByExt(project, it.extension, GlobalSearchScope.projectScope(project)) }
            .map { Path.of(it.path) }
            .sorted()

    /** Source below [root], without scripts. Generated output below `build` has its own root. */
    fun below(root: Path): List<Pair<Path, SourceLanguage>> {
        val files = ArrayList<Pair<Path, SourceLanguage>>()
        if (!Files.isDirectory(root)) return files
        Files.walkFileTree(
            root,
            // Projects share source between targets with symbolic links.
            EnumSet.of(FileVisitOption.FOLLOW_LINKS),
            Int.MAX_VALUE,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    ProgressManager.checkCanceled()
                    val language = SourceLanguage.of(file)
                    if (attrs.isRegularFile && language != null) files.add(file to language)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    // Its text is not available either, so it can hold every name.
                    // A link to a directory above it holds only files that this walk visits.
                    if (exc !is FileSystemLoopException)
                        files.add(file to (SourceLanguage.of(file) ?: SourceLanguage.KOTLIN))
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return files.sortedBy { it.first }
    }
}
