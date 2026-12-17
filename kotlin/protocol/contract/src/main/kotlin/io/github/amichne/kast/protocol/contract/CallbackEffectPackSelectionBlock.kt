package io.github.amichne.kast.protocol.contract

/** The failures one declared pack file can have on its own, after the manifest has loaded. */
sealed interface CallbackEffectPackFileFailure : CallbackEffectPackFailure

/** What a rejected pack file tells about the pack it declares. */
sealed interface CallbackEffectPackFileSubject {
    /** The file failed before Kast could read its pack id, so it can declare any pack. */
    data object Unidentified : CallbackEffectPackFileSubject

    /** The file declares this pack id. */
    data class Identified(val pack: CallbackEffectPackIdDocument) : CallbackEffectPackFileSubject
}

/** The pack a rejected file declares, when Kast read its id before the failure. */
val CallbackEffectPackFileFailure.subject: CallbackEffectPackFileSubject
    get() =
        when (this) {
            is CallbackEffectPackFailure.Unreadable,
            is CallbackEffectPackFailure.Oversized,
            is CallbackEffectPackFailure.TooManyRules,
            is CallbackEffectPackFailure.MalformedDocument,
            is CallbackEffectPackFailure.UnknownFormat -> CallbackEffectPackFileSubject.Unidentified
            is CallbackEffectPackFailure.DuplicatePackId -> CallbackEffectPackFileSubject.Identified(pack)
            is CallbackEffectPackFailure.DuplicateRuleId -> CallbackEffectPackFileSubject.Identified(pack)
        }

/** Whether a rejected pack file rejects a query with this selection. */
enum class CallbackEffectPackSelectionBlock {
    /** The file can declare a selected pack, so the query cannot run without it. */
    BLOCKS,

    /** The file declares only a pack that the selection does not name. */
    SPARES;

    companion object {
        /**
         * A bare selection applies every pack, so every rejected file blocks it. A named selection is blocked by a file
         * that declares a named pack, and by a file whose pack id is unknown, because that file can declare a named
         * pack.
         */
        fun of(
            selection: CallbackEffectPackSelection,
            subject: CallbackEffectPackFileSubject,
        ): CallbackEffectPackSelectionBlock =
            when (selection) {
                CallbackEffectPackSelection.All -> BLOCKS
                is CallbackEffectPackSelection.Named ->
                    when (subject) {
                        CallbackEffectPackFileSubject.Unidentified -> BLOCKS
                        is CallbackEffectPackFileSubject.Identified ->
                            if (subject.pack in selection.ids) BLOCKS else SPARES
                    }
            }
    }
}
