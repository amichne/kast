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
    fun admit(): Refinement<EvidenceGeneration, EvidenceGenerationFailure> = EvidenceGeneration.read(encoded)

    override fun toString(): String = "GenerationField"

    companion object {
        fun published(generation: EvidenceGeneration): GenerationField = GenerationField(generation.encoded())
    }

    internal object Codec : KSerializer<GenerationField> {
        override val descriptor = Long.serializer().descriptor

        override fun deserialize(decoder: Decoder): GenerationField = GenerationField(decoder.decodeLong())

        override fun serialize(encoder: Encoder, value: GenerationField) = encoder.encodeLong(value.encoded)
    }
}
