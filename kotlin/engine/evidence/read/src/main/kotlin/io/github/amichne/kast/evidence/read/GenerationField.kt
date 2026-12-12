package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.EvidenceGenerationFailure
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * An untrusted field of a complete serialized record. It has no standalone serializer. Preserve the original number
 * until the owner of that record admits its schema and shape. For example a mixed live and published response is
 * malformed even if the number is negative.
 */
@JvmInline
value class GenerationField private constructor(private val encoded: Long) {
    @EvidenceRepresentation
    @JvmSynthetic
    internal fun admit(): Refinement<EvidenceGeneration, EvidenceGenerationFailure> = EvidenceGeneration.read(encoded)

    override fun toString(): String = "GenerationField"

    companion object {
        @EvidenceCodec
        fun published(generation: EvidenceGeneration): GenerationField = GenerationField(generation.encoded())
    }

    internal object Codec : KSerializer<GenerationField> {
        override val descriptor = Long.serializer().descriptor

        override fun deserialize(decoder: Decoder): GenerationField = GenerationField(decoder.decodeLong())

        override fun serialize(encoder: Encoder, value: GenerationField) = encoder.encodeLong(value.encoded)
    }
}

/**
 * Only the codecs for the containing records may cross this boundary. The compiler requires an explicit opt-in and the
 * architecture gate checks the actual calling owners. This conveys no live read authority.
 */
@RequiresOptIn(message = "Only an admitted document codec may decode or issue detached evidence.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CONSTRUCTOR)
annotation class EvidenceCodec

/** Owner-private representation methods also have an exact set of checked callers. */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
internal annotation class EvidenceRepresentation

sealed interface DecodedBasis<out L : Any> {
    data class Published(val generation: EvidenceGeneration) : DecodedBasis<Nothing>

    data class Live<L : Any>(val document: L) : DecodedBasis<L>

    data class InvalidGeneration(val failure: EvidenceGenerationFailure) : DecodedBasis<Nothing>

    data object ConflictingOrMissing : DecodedBasis<Nothing>
}

/** Reject contradictory fields before refining the number. Preserve the wire's failure order. */
internal fun <L : Any> decodeBasis(generation: GenerationField?, live: L?): DecodedBasis<L> =
    when {
        generation != null && live == null ->
            when (val admitted = generation.admit()) {
                is Refinement.Refined -> DecodedBasis.Published(admitted.value)
                is Refinement.Rejected -> DecodedBasis.InvalidGeneration(admitted.failure)
            }
        generation == null && live != null -> DecodedBasis.Live(live)
        else -> DecodedBasis.ConflictingOrMissing
    }
