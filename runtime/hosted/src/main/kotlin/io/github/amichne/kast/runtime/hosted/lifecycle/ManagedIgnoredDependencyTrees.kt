package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileTypes.FileTypeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Package-manager trees that hold no workspace Kotlin or Java source. The IDE skips an ignored name during refresh,
 * scanning and indexing, so a workspace with these trees no longer walks and indexes their files as plain text.
 */
internal enum class IgnoredDependencyTree(val pattern: String) {
    NODE_MODULES("node_modules"),
    PYTHON_VIRTUAL_ENVIRONMENT(".venv"),
}

/** The ignored-files list with every dependency-tree name present once; existing entries keep their order. */
internal fun withIgnoredDependencyTrees(current: String): String {
    val entries = current.split(';').filter(String::isNotEmpty)
    val missing = IgnoredDependencyTree.entries.map(IgnoredDependencyTree::pattern).filter { it !in entries }
    return if (missing.isEmpty()) current else (entries + missing).joinToString(";", postfix = ";")
}

/** Only the managed Host owns its IDE configuration, so a user's own IDE never receives this setting. */
internal suspend fun ManagedHeadlessHost.ignoreDependencyTrees() {
    val manager = FileTypeManager.getInstance()
    val current = manager.ignoredFilesList
    val desired = withIgnoredDependencyTrees(current)
    if (desired == current) {
        recordManagedHeadless(ManagedHeadlessObservation.DependencyTreesAlreadyIgnored)
        return
    }
    withContext(Dispatchers.EDT) { WriteAction.run<RuntimeException> { manager.ignoredFilesList = desired } }
    recordManagedHeadless(ManagedHeadlessObservation.DependencyTreesIgnored)
}
