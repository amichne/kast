package io.github.amichne.kast.change.apply

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SourceRoot
import java.nio.file.FileSystem
import java.nio.file.InvalidPathException

/** Lexical checks only. The caller selects the filesystem when it binds the physical adapter. */
class MutationPathSyntax(private val fileSystem: FileSystem) {
    /** Lexical decoding only. The receipt decoder classifies a malformed spelling before any owner comparison. */
    internal fun path(spelling: String) = fileSystem.getPath(spelling)

    internal fun strictlyContains(
        workspace: CanonicalWorkspaceRoot,
        source: SourceRoot,
        target: SymbolDiscoveryFileIdentity.Workspace,
    ): Boolean =
        try {
            val root = fileSystem.getPath(workspace.value).resolve(source.location.value).normalize()
            val file = fileSystem.getPath(target.path.value)
            file != root && file.startsWith(root)
        } catch (_: InvalidPathException) {
            false
        }
}
