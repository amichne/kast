package io.github.amichne.kast.symbol.contract

/**
 * A discovery answers which declarations a scope holds, and an empty answer states an absence. Each target enumerates
 * the request's own scope and constraints, so those are the sources that its completeness rests on.
 */
fun SymbolDiscoveryRequest.evidenceSources(): EvidenceSources =
    when (target) {
        is SymbolDiscoveryTarget.All,
        is SymbolDiscoveryTarget.Name,
        is SymbolDiscoveryTarget.LibraryFunction,
        is SymbolDiscoveryTarget.Location,
        is SymbolDiscoveryTarget.Text,
        is SymbolDiscoveryTarget.TextDeclarations -> EvidenceSources(scope.scope, constraints)
    }
