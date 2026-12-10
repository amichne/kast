package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryObserver
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryPresence
import java.nio.file.Files
import java.nio.file.Path

/** Reads the disk: the model imports Gradle's conventional source directories whether or not they exist. */
internal object RelationDiskDirectoryObserver : SymbolDiscoveryDirectoryObserver {
    override fun observe(path: Path): SymbolDiscoveryDirectoryPresence =
        if (Files.exists(path)) SymbolDiscoveryDirectoryPresence.PRESENT else SymbolDiscoveryDirectoryPresence.ABSENT
}
