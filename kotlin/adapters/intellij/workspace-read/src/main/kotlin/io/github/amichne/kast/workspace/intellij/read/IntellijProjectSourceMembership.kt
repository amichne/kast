package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock

/** Native search-scope predicate; the workspace adapter retains sole file-index authority. */
object IntellijProjectSourceMembership {
    @RequiresReadLock
    fun contains(project: Project, file: VirtualFile): Boolean {
        val index = ProjectFileIndex.getInstance(project)
        return index.isInSourceContent(file) && !index.isExcluded(file)
    }

    /**
     * Whether the source root of [file] is in a directory that a module excludes. The Gradle import excludes the build
     * directory of each project, so such a root holds the output of a build, also when no model marks it as generated.
     */
    @RequiresReadLock
    fun isInExcludedDirectory(project: Project, file: VirtualFile): Boolean {
        val index = ProjectFileIndex.getInstance(project)
        return index.getSourceRootForFile(file)?.parent?.let(index::isExcluded) == true
    }

    /**
     * Whether [file] is a compiled file in the classes of a library or a JDK. The source that a library attaches
     * declares each function again, but a use binds to the class file.
     */
    @RequiresReadLock
    fun isCompiledLibraryFile(project: Project, file: VirtualFile): Boolean =
        file.fileType.isBinary && ProjectFileIndex.getInstance(project).isInLibraryClasses(file)

    /** Whether the content of a module also holds [file], a class file of a library that is a directory. */
    @RequiresReadLock
    fun isCompiledLibraryFileInContent(project: Project, file: VirtualFile): Boolean =
        isCompiledLibraryFile(project, file) && ProjectFileIndex.getInstance(project).getModuleForFile(file) != null

    /** Each module that compiles [file]. There are several when Gradle projects share a source folder. */
    @RequiresReadLock
    fun owners(project: Project, file: VirtualFile): Set<Module> =
        ProjectFileIndex.getInstance(project).getModulesForFile(file, false)

    /** The one module of [owners] for which IntelliJ reads [file]. */
    @RequiresReadLock
    fun reader(project: Project, file: VirtualFile): Module? =
        ProjectFileIndex.getInstance(project).getModuleForFile(file)
}
