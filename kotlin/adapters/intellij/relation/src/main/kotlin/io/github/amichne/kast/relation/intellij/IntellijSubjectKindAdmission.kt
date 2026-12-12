package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind

/**
 * Refuses a relation that the subject's kind cannot take part in, before any search. Only a function or a property
 * overrides or is overridden. Asked of any other kind, the search would enumerate unrelated definitions and end
 * incomplete on each one, which reads as a failed read and not as a request to correct.
 */
internal fun IntellijRelationSubjectLookup.Found.admitKind(meaning: RelationMeaning): IntellijRelationSubjectLookup =
    when (meaning) {
        RelationMeaning.Overrides ->
            when (evidence.kind) {
                CompilerSymbolKind.FUNCTION,
                CompilerSymbolKind.PROPERTY -> this
                CompilerSymbolKind.CLASSLIKE,
                CompilerSymbolKind.CONSTRUCTOR,
                CompilerSymbolKind.ENUM_ENTRY,
                CompilerSymbolKind.TYPE_ALIAS ->
                    IntellijRelationSubjectLookup.Rejected(IntellijRelationSubjectFailure.UNSUPPORTED_SUBJECT)
            }
        RelationMeaning.References,
        RelationMeaning.Callers,
        RelationMeaning.Callees,
        RelationMeaning.TypeUses,
        RelationMeaning.Implementations,
        RelationMeaning.Inheritors,
        RelationMeaning.Supers -> this
    }
