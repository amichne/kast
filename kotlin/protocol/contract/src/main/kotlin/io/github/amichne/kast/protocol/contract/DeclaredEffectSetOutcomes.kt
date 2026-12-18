package io.github.amichne.kast.protocol.contract

/** Where a document came from, so that every failure names its file. */
sealed interface CallbackEffectDocumentSource {
    data object Manifest : CallbackEffectDocumentSource

    data class EffectSet(val path: DeclaredEffectSetPath) : CallbackEffectDocumentSource
}

/**
 * Every way the declared sets can fail to load. A manifest failure rejects every query that applies sets. A
 * [DeclaredEffectSetFileFailure] rejects only a query whose selection the file can block; Kast never runs without a set
 * it selected.
 */
sealed interface DeclaredEffectSetFailure {
    data object ManifestMissing : DeclaredEffectSetFailure

    /** The workspace still holds the pre-1.0.0 manifest, [LEGACY_CALLBACK_EFFECT_MANIFEST_FILE]. */
    data object LegacyManifest : DeclaredEffectSetFailure

    data class Unreadable(val source: CallbackEffectDocumentSource) : DeclaredEffectSetFileFailure

    data class Oversized(val source: CallbackEffectDocumentSource) : DeclaredEffectSetFileFailure

    data class TooManyRules(val path: DeclaredEffectSetPath) : DeclaredEffectSetFileFailure

    data class MalformedDocument(val source: CallbackEffectDocumentSource) : DeclaredEffectSetFileFailure

    data class UnknownFormat(val source: CallbackEffectDocumentSource) : DeclaredEffectSetFileFailure

    /** The document declares format 1, which Kast read before 1.0.0. */
    data class RetiredFormat(val source: CallbackEffectDocumentSource) : DeclaredEffectSetFileFailure

    data class InvalidPattern(val pattern: DeclaredEffectSetPatternDocument) : DeclaredEffectSetFailure

    data class OutsideWorkspace(val pattern: DeclaredEffectSetPatternDocument) : DeclaredEffectSetFailure

    data class UnmatchedPattern(val pattern: DeclaredEffectSetPatternDocument) : DeclaredEffectSetFailure

    /** The directory a pattern names could not be listed. */
    data class PatternUnreadable(val pattern: DeclaredEffectSetPatternDocument) : DeclaredEffectSetFailure

    data object TooManySets : DeclaredEffectSetFailure

    data class DuplicateSetId(
        val set: DeclaredEffectSetIdDocument,
        val first: DeclaredEffectSetPath,
        val second: DeclaredEffectSetPath,
    ) : DeclaredEffectSetFileFailure

    data class DuplicateRuleId(val set: DeclaredEffectSetIdDocument, val rule: CallbackEffectRuleIdDocument) :
        DeclaredEffectSetFileFailure

    data class UnknownSetId(val set: DeclaredEffectSetIdDocument) : DeclaredEffectSetFailure
}

/** One declared set file's own outcome. */
sealed interface DeclaredEffectSetLoad {
    val path: DeclaredEffectSetPath

    class Admitted(val set: AdmittedDeclaredEffectSet) : DeclaredEffectSetLoad {
        override val path: DeclaredEffectSetPath
            get() = set.path
    }

    data class Rejected(override val path: DeclaredEffectSetPath, val failure: DeclaredEffectSetFileFailure) :
        DeclaredEffectSetLoad
}
