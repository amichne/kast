package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * How Kast knows that a callback runs, from the strongest class to the weakest one. The compiler or a body that Kast
 * read proves the first two. The last two are claims that Kast repeats and does not verify.
 */
@Serializable
enum class CallbackEvidenceClassDocument {
    /** The compiler copies the lambda into the call site. */
    INLINE_PARAMETER,

    /** A scan of source bodies found each invocation of the callback. */
    SCANNED_BODY,

    /** Kast reviewed the bytecode of this standard library function, and the digest of its classes matches. */
    REVIEWED_STANDARD_LIBRARY_CONTRACT,

    /**
     * The binary declares `callsInPlace` for a parameter that is not inline. The Kotlin compiler does not verify it.
     */
    ASSERTED_CONTRACT,

    /** A workspace set rule states the effect. */
    DECLARED_RULE,
}

/** The one class of evidence that names a later invoker. */
@Serializable
enum class CallbackDeclaredRuleEvidenceDocument {
    DECLARED_RULE
}

/** The weakest class in the callback evidence of an answer. Serialization omits [Unused]. */
@Serializable(with = WeakestCallbackEvidenceSerializer::class)
sealed interface WeakestCallbackEvidenceDocument {
    /** No caller, callee or walk evidence in the answer rests on a callback. */
    data object Unused : WeakestCallbackEvidenceDocument

    data class Weakest(val evidence: CallbackEvidenceClassDocument) : WeakestCallbackEvidenceDocument

    /** An answer that needs both operands is as weak as the weaker one. */
    fun and(other: WeakestCallbackEvidenceDocument): WeakestCallbackEvidenceDocument =
        when (this) {
            Unused -> other
            is Weakest ->
                when (other) {
                    Unused -> this
                    is Weakest -> Weakest(maxOf(evidence, other.evidence))
                }
        }
}

/** The field that holds this value states absence, so the value itself is always one class. */
internal object WeakestCallbackEvidenceSerializer : KSerializer<WeakestCallbackEvidenceDocument> {
    private val delegate = CallbackEvidenceClassDocument.serializer()
    override val descriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: WeakestCallbackEvidenceDocument) =
        when (value) {
            WeakestCallbackEvidenceDocument.Unused ->
                throw SerializationException("An answer without callback evidence omits its weakest class")
            is WeakestCallbackEvidenceDocument.Weakest -> delegate.serialize(encoder, value.evidence)
        }

    override fun deserialize(decoder: Decoder): WeakestCallbackEvidenceDocument =
        WeakestCallbackEvidenceDocument.Weakest(delegate.deserialize(decoder))
}
