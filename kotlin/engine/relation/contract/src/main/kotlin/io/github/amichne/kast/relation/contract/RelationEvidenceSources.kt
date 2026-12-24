package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolSearchScope

/** The sources that a completeness claim of one relation rests on. Each owned root there must be imported. */
data class RelationEvidenceSources(val scope: SymbolSearchScope, val constraints: SymbolDiscoveryConstraints)

/**
 * A search scope selects the rows, and for most meanings it also holds every site that decides them. A caller can be
 * code inside the scope that runs a lambda created outside it, so the callers of a declaration are complete only over
 * the workspace-wide [CallbackEvidenceDomain], which holds every search scope.
 */
fun RelationRequest.evidenceSources(): RelationEvidenceSources =
    when (meaning) {
        RelationMeaning.Callers ->
            CallbackEvidenceDomain.forRequest(this).let { RelationEvidenceSources(it.sources, it.constraints) }
        RelationMeaning.References,
        RelationMeaning.TypeUses,
        RelationMeaning.Callees,
        RelationMeaning.Implementations,
        RelationMeaning.Inheritors,
        RelationMeaning.Overrides,
        RelationMeaning.Supers -> RelationEvidenceSources(searchScope, searchConstraints)
    }
