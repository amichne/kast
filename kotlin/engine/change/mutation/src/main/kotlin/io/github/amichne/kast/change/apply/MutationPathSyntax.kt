package io.github.amichne.kast.change.apply

import java.nio.file.FileSystem

/** Lexical checks only. The caller selects the filesystem when it binds the physical adapter. */
class MutationPathSyntax(private val fileSystem: FileSystem) {
    /** Lexical decoding only. The receipt decoder classifies a malformed spelling before any owner comparison. */
    internal fun path(spelling: String) = fileSystem.getPath(spelling)
}
