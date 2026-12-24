package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.EvidenceSources

/** The sources that a completeness claim of one relation rests on. Each owned root there must be imported. */
typealias RelationEvidenceSources = EvidenceSources

/**
 * A search scope selects the rows, and for most meanings it also holds every site that decides them. The callers and
 * the callees of a declaration read the callback graph: code inside the scope can run a lambda created outside it, and
 * a declaration can run a lambda that a call site outside the scope supplies. Both are complete only over the
 * workspace-wide [CallbackEvidenceDomain], which holds every search scope.
 */
fun RelationRequest.evidenceSources(): RelationEvidenceSources =
    when (meaning) {
        RelationMeaning.Callers,
        RelationMeaning.Callees ->
            CallbackEvidenceDomain.forRequest(this).let { RelationEvidenceSources(it.sources, it.constraints) }
        RelationMeaning.References,
        RelationMeaning.TypeUses,
        RelationMeaning.Implementations,
        RelationMeaning.Inheritors,
        RelationMeaning.Overrides,
        RelationMeaning.Supers -> RelationEvidenceSources(searchScope, searchConstraints)
    }
