package io.github.amichne.kast.workspace.intellij.read

import java.nio.file.Files
import java.nio.file.Path

/**
 * Why the virtual file system resolves nothing at [scope]. Its snapshot can miss a file that was just created, so only
 * the file system proves absence.
 */
fun unresolvedSourceScope(scope: Path): ProjectSourceFileFailure =
    if (Files.notExists(scope)) ProjectSourceFileFailure.ABSENT else ProjectSourceFileFailure.UNAVAILABLE
