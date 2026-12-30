package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.NewVirtualFile

/**
 * Marks every file that the IDE knows and that one of [reports] names, so that the next refresh of [sessions] compares
 * it with the disk. Marks by the rules of the platform for the same report, and refreshes nothing itself.
 *
 * Belongs before the first session: the platform applies its own copy of the reports only in a recursive one. That copy
 * can be incomplete for a moment, so Kast applies its own first.
 */
internal fun markReportedChanges(reports: List<NativeWatchReport>, sessions: List<RefreshSessionRoots>) {
    val links = PlannedLinks(sessions)
    reports.forEach { markReported(it, links) }
    val files = LocalFileSystem.getInstance()
    // The platform applies its copy here, with its own map of all links. The list has no root to mark in addition.
    if (files is LocalFileSystemImpl) files.markSuspiciousFilesDirty(emptyList())
}

/**
 * The planned roots that the IDE reaches through a symbolic link. The watcher reports the real path of a change. Any
 * other link, such as a linked build file, is not here, so only the platform's own copy of the reports covers it.
 */
private class PlannedLinks(sessions: List<RefreshSessionRoots>) {
    private val realToLinked: Map<String, List<String>> =
        sessions
            .flatMap { it.roots }
            .mapNotNull { root -> root.canonicalPath?.takeIf { it != root.path }?.let { it to root.path } }
            .groupBy({ it.first }, { it.second })

    /** The paths by which the IDE can know the file that the watcher reported at [path]. */
    fun pathsOf(path: String): List<String> = buildList {
        add(path)
        for ((real, linked) in realToLinked) when {
            "$path/".startsWith("$real/") -> linked.mapTo(this) { it + path.removePrefix(real) }
            "$real/".startsWith("${path.trimEnd('/')}/") -> addAll(linked)
        }
    }
}

private fun markReported(report: NativeWatchReport, links: PlannedLinks) =
    when (report) {
        is NativeWatchReport.Changed -> links.pathsOf(report.path).forEach(::markFile)
        is NativeWatchReport.CreatedOrDeleted -> links.pathsOf(report.path).forEach(::markTree)
        is NativeWatchReport.Directory ->
            links.pathsOf(report.path).forEach {
                markKnown(it) { directory -> directory.cachedChildren.forEach(::markWithParents) }
            }
        is NativeWatchReport.Tree -> links.pathsOf(report.path).forEach(::markTree)
        NativeWatchReport.Everything ->
            ManagingFS.getInstance().localRoots.filterIsInstance<NewVirtualFile>().forEach {
                it.markDirtyRecursively()
            }
    }

private fun markTree(path: String) = markKnown(path, NewVirtualFile::markDirtyRecursively)

private fun markFile(path: String) {
    LocalFileSystem.getInstance().findFileByPathIfCached(path)?.let(::markWithParents)
}

/** Marks the file at [path] and applies [below] to it. If the IDE does not know it, marks its nearest known parent. */
private fun markKnown(path: String, below: (NewVirtualFile) -> Unit) {
    val files = LocalFileSystem.getInstance()
    val known = files.findFileByPathIfCached(path)
    if (known == null)
        generateSequence(path.parentPath()) { it.parentPath() }
            .firstNotNullOfOrNull(files::findFileByPathIfCached)
            ?.let(::markWithParents)
    else {
        markWithParents(known)
        if (known is NewVirtualFile) below(known)
    }
}

private fun String.parentPath(): String? = takeIf { it != "/" }?.substringBeforeLast('/')?.ifEmpty { "/" }

/**
 * Marks each parent too. The mark of the platform stops at a file that is dirty already, and a file can stay dirty
 * below a clean parent when its mark came while a refresh compared the parent. A refresh never visits such a file.
 */
private fun markWithParents(file: VirtualFile) =
    generateSequence(file, VirtualFile::getParent).filterIsInstance<NewVirtualFile>().forEach(NewVirtualFile::markDirty)
