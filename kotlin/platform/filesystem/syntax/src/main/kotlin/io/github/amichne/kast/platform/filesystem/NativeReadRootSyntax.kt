package io.github.amichne.kast.platform.filesystem

import io.github.amichne.kast.evidence.read.ReadRootSyntax
import java.nio.file.FileSystems

/** The lexical codec receives the native provider here, without acquiring file access or a read lease. */
val nativeReadRootSyntax: ReadRootSyntax = ReadRootSyntax(FileSystems.getDefault())
