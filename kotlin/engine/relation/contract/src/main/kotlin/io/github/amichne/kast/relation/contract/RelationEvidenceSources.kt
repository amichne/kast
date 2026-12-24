package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.EvidenceSources

/** The sources that a completeness claim of one relation rests on. Each owned root there must be imported. */
typealias RelationEvidenceSources = EvidenceSources

/**
 * A search scope selects the rows. It does not hold every site that decides them: a supertype outside the scope makes a
 * class inside it an implementation, the type of a receiver declared outside it resolves a reference inside it, and a
 * call site outside it supplies a lambda that a declaration inside it runs. Each meaning is thus complete only over the
 * workspace-wide [CallbackEvidenceDomain], which holds every search scope.
 */
fun RelationRequest.evidenceSources(): RelationEvidenceSources =
    when (meaning) {
        RelationMeaning.References,
        RelationMeaning.TypeUses,
        RelationMeaning.Callers,
        RelationMeaning.Callees,
        RelationMeaning.Implementations,
        RelationMeaning.Inheritors,
        RelationMeaning.Overrides,
        RelationMeaning.Supers ->
            CallbackEvidenceDomain.forRequest(this).let { RelationEvidenceSources(it.sources, it.constraints) }
    }
