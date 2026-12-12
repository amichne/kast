package io.github.amichne.kast.protocol.contract

/** Where a document came from, so that every failure names its file. */
sealed interface CallbackEffectDocumentSource {
    data object Manifest : CallbackEffectDocumentSource

    data class Pack(val path: CallbackEffectPackPath) : CallbackEffectDocumentSource
}

/**
 * Every way the declared packs can fail to load. A manifest failure rejects every query that applies packs. A
 * [CallbackEffectPackFileFailure] rejects only a query whose selection the file can block; Kast never runs without a
 * pack it selected.
 */
sealed interface CallbackEffectPackFailure {
    data object ManifestMissing : CallbackEffectPackFailure

    data class Unreadable(val source: CallbackEffectDocumentSource) : CallbackEffectPackFileFailure

    data class Oversized(val source: CallbackEffectDocumentSource) : CallbackEffectPackFileFailure

    data class TooManyRules(val path: CallbackEffectPackPath) : CallbackEffectPackFileFailure

    data class MalformedDocument(val source: CallbackEffectDocumentSource) : CallbackEffectPackFileFailure

    data class UnknownFormat(val source: CallbackEffectDocumentSource) : CallbackEffectPackFileFailure

    data class InvalidPattern(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    data class OutsideWorkspace(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    data class UnmatchedPattern(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    /** The directory a pattern names could not be listed. */
    data class PatternUnreadable(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    data object TooManyPacks : CallbackEffectPackFailure

    data class DuplicatePackId(
        val pack: CallbackEffectPackIdDocument,
        val first: CallbackEffectPackPath,
        val second: CallbackEffectPackPath,
    ) : CallbackEffectPackFileFailure

    data class DuplicateRuleId(val pack: CallbackEffectPackIdDocument, val rule: CallbackEffectRuleIdDocument) :
        CallbackEffectPackFileFailure

    data class UnknownPackId(val pack: CallbackEffectPackIdDocument) : CallbackEffectPackFailure
}

/** One declared pack file's own outcome. */
sealed interface CallbackEffectPackLoad {
    val path: CallbackEffectPackPath

    class Admitted(val pack: AdmittedCallbackEffectPack) : CallbackEffectPackLoad {
        override val path: CallbackEffectPackPath
            get() = pack.path
    }

    data class Rejected(override val path: CallbackEffectPackPath, val failure: CallbackEffectPackFileFailure) :
        CallbackEffectPackLoad
}
