package io.github.amichne.kast.protocol.contract

/** What a request has from the imported Gradle model that an earlier answer used. */
enum class ModelBinding {
    /** Nothing: the request names its subject, so each Host can answer it from the newest model. */
    NAMED_SUBJECT,

    /** An exact reference. The Host that issued it can find the same declaration again in a newer model. */
    EXACT_REFERENCE,

    /** A part of an earlier answer that a newer model does not have. The request asks something new about it. */
    RETAINED_PART,

    /** The earlier answer itself: the request reads the rest of it, or only the source text at a place in it. */
    EARLIER_ANSWER,
}

fun QueryRunRequest.modelBinding(): ModelBinding =
    when (this) {
        is QueryRunRequest.ReadResult,
        is QueryRunRequest.Resume -> ModelBinding.EARLIER_ANSWER
        is QueryRunRequest.Run -> from.modelBinding()
    }

private fun QueryFromDocument.modelBinding(): ModelBinding =
    when (this) {
        is QueryFromDocument.References -> ModelBinding.EXACT_REFERENCE
        is QueryFromDocument.Result,
        is QueryFromDocument.Impact -> ModelBinding.RETAINED_PART
        is QueryFromDocument.Symbols,
        is QueryFromDocument.TextWord,
        is QueryFromDocument.Library,
        is QueryFromDocument.DeclarationKey,
        is QueryFromDocument.Location -> ModelBinding.NAMED_SUBJECT
    }

fun SourceReadRequest.modelBinding(): ModelBinding =
    when (page) {
        is SourceReadPageDocument.Continue -> ModelBinding.EARLIER_ANSWER
        SourceReadPageDocument.First ->
            when (anchor) {
                is SourceReadAnchorDocument.Symbol,
                is SourceReadAnchorDocument.SnapshotSymbol -> ModelBinding.EXACT_REFERENCE
                is SourceReadAnchorDocument.Candidate,
                is SourceReadAnchorDocument.Source -> entities.modelBinding()
            }
    }

/** Kast resolves the target of an entity in the model. The text alone does not depend on the model. */
private fun SourceEntitySelectionDocument.modelBinding(): ModelBinding =
    when (this) {
        SourceEntitySelectionDocument.None -> ModelBinding.EARLIER_ANSWER
        is SourceEntitySelectionDocument.Matching -> ModelBinding.RETAINED_PART
    }
