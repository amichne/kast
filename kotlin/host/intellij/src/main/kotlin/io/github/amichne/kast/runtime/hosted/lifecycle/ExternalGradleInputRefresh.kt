package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.runtime.hosted.isWithin
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot

/** Whether the file system view of the inputs outside the workspace root now matches the disk. */
internal enum class ExternalGradleInputRefresh {
    REFRESHED,

    /** An input left the disk, the view could not find it, or the refresh did not finish within the allowance. */
    UNREFRESHED,
}

/**
 * Compares a saved import's input checksums with the current input files.
 *
 * The lifecycle refresh covers only inputs inside the workspace root. Gradle also tracks inputs outside it, such as
 * `gradle.properties` in the Gradle user home, so those are refreshed by their exact paths before any checksum is read.
 * An unfinished refresh, or an input that the file system view cannot read, rejects reuse.
 *
 * [inputs] holds the paths of the existing inputs. [checksums] reads them in one consistent read and answers null when
 * any input is unavailable. A zero checksum names no content, as in the native tracker.
 */
internal suspend fun compareGradleInputChecksums(
    saved: Map<String, Long>,
    inputs: List<String>,
    root: CanonicalWorkspaceRoot,
    refreshExternal: suspend (List<String>) -> ExternalGradleInputRefresh,
    checksums: suspend (List<String>) -> Map<String, Long>?,
): ManagedImportReuse {
    val external = inputs.filterNot { it.isWithin(root) }
    if (external.isNotEmpty() && refreshExternal(external) != ExternalGradleInputRefresh.REFRESHED)
        return ManagedImportReuse.EXTERNAL_INPUTS_UNREFRESHED
    val current = checksums(inputs) ?: return ManagedImportReuse.INPUTS_UNAVAILABLE
    return if (saved == current.filterValues { it != 0L }) ManagedImportReuse.CURRENT
    else ManagedImportReuse.INPUTS_CHANGED
}
