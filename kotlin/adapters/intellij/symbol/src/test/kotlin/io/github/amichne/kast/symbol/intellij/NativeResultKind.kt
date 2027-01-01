package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget

/** The kind that a native name discovery returns; the other targets never reach its projector. */
internal fun SymbolDiscoveryTarget.nativeResultKind(): SymbolDiscoveryKind =
    when (this) {
        is SymbolDiscoveryTarget.Name -> resultKind
        is SymbolDiscoveryTarget.All -> resultKind
        is SymbolDiscoveryTarget.LibraryFunction,
        is SymbolDiscoveryTarget.TextDeclarations,
        is SymbolDiscoveryTarget.Location,
        is SymbolDiscoveryTarget.Text -> error("native name discovery received ${this::class.simpleName}")
    }
