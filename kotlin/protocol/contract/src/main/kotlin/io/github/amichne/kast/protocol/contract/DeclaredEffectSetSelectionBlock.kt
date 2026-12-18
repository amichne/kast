package io.github.amichne.kast.protocol.contract

/** The failures one declared set file can have on its own, after the manifest has loaded. */
sealed interface DeclaredEffectSetFileFailure : DeclaredEffectSetFailure

/** What a rejected set file tells about the set it declares. */
sealed interface DeclaredEffectSetFileSubject {
    /** The file failed before Kast could read its set id, so it can declare any set. */
    data object Unidentified : DeclaredEffectSetFileSubject

    /** The file declares this set id. */
    data class Identified(val set: DeclaredEffectSetIdDocument) : DeclaredEffectSetFileSubject
}

/** The set a rejected file declares, when Kast read its id before the failure. */
val DeclaredEffectSetFileFailure.subject: DeclaredEffectSetFileSubject
    get() =
        when (this) {
            is DeclaredEffectSetFailure.Unreadable,
            is DeclaredEffectSetFailure.Oversized,
            is DeclaredEffectSetFailure.TooManyRules,
            is DeclaredEffectSetFailure.MalformedDocument,
            is DeclaredEffectSetFailure.UnknownFormat,
            is DeclaredEffectSetFailure.RetiredFormat -> DeclaredEffectSetFileSubject.Unidentified
            is DeclaredEffectSetFailure.DuplicateSetId -> DeclaredEffectSetFileSubject.Identified(set)
            is DeclaredEffectSetFailure.DuplicateRuleId -> DeclaredEffectSetFileSubject.Identified(set)
        }

/** Whether a rejected set file rejects a query with this selection. */
enum class DeclaredEffectSetSelectionBlock {
    /** The file can declare a selected set, so the query cannot run without it. */
    BLOCKS,

    /** The file declares only a set that the selection does not name. */
    SPARES;

    companion object {
        /**
         * A bare selection applies every set, so every rejected file blocks it. A named selection is blocked by a file
         * that declares a named set, and by a file whose set id is unknown, because that file can declare a named set.
         */
        fun of(
            selection: DeclaredEffectSetSelection,
            subject: DeclaredEffectSetFileSubject,
        ): DeclaredEffectSetSelectionBlock =
            when (selection) {
                DeclaredEffectSetSelection.All -> BLOCKS
                is DeclaredEffectSetSelection.Named ->
                    when (subject) {
                        DeclaredEffectSetFileSubject.Unidentified -> BLOCKS
                        is DeclaredEffectSetFileSubject.Identified ->
                            if (subject.set in selection.ids) BLOCKS else SPARES
                    }
            }
    }
}
