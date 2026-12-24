package io.github.amichne.kast.traversal.contract

private const val TRAVERSAL_CONTINUATION_FINGERPRINT_LENGTH = 64

@JvmInline
value class TraversalContinuationFingerprint private constructor(val value: String) {
    init {
        require(
            value.length == TRAVERSAL_CONTINUATION_FINGERPRINT_LENGTH &&
                value.all { character -> character in '0'..'9' || character in 'a'..'f' }
        )
    }

    companion object {
        internal fun established(raw: String): TraversalContinuationFingerprint = TraversalContinuationFingerprint(raw)
    }
}
