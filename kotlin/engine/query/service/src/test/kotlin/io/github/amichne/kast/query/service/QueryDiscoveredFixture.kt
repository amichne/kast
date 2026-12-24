package io.github.amichne.kast.query.service

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryResult
import io.github.amichne.kast.workspace.contract.assumedImported

/** A discovery answer of a fake port, which reads no source and so assumes that its sources were imported. */
internal fun discovered(outcome: SymbolDiscoveryOutcome): SymbolDiscoveryResult =
    SymbolDiscoveryResult.Discovered(outcome, assumedImported)
