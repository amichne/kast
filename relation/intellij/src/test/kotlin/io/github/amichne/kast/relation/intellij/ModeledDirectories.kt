package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryObserver
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryPresence

/**
 * A starting fact of a case whose source roots are modeled and never written to disk: every directory it names exists.
 * A case about a path that does not exist supplies its own observer.
 */
internal val EveryDirectoryPresent = SymbolDiscoveryDirectoryObserver { SymbolDiscoveryDirectoryPresence.PRESENT }
