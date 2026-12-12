package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

enum class PositiveGenerationFailure {
    NOT_POSITIVE
}

/** Some published documents require a positive revision even though generation zero is valid elsewhere. */
@JvmInline
value class PositiveGeneration private constructor(private val admitted: EvidenceGeneration) {
    fun matches(generation: EvidenceGeneration): Boolean = admitted == generation

    override fun toString(): String = "PositiveGeneration"

    companion object {
        fun from(generation: EvidenceGeneration): Refinement<PositiveGeneration, PositiveGenerationFailure> =
            if (generation.encoded() > 0) Refinement.Refined(PositiveGeneration(generation))
            else Refinement.Rejected(PositiveGenerationFailure.NOT_POSITIVE)
    }

    internal object Codec : KSerializer<PositiveGeneration> {
        override val descriptor = Long.serializer().descriptor

        override fun serialize(encoder: Encoder, value: PositiveGeneration) =
            encoder.encodeLong(value.admitted.encoded())

        // The numeric schema excludes quoted digits even in lenient payload decoders.
        private fun JsonDecoder.positiveRevisionNumber(): Long {
            val field = decodeJsonElement()
            if (field !is JsonPrimitive || field.isString) throw SerializationException("Expected a number")
            return field.longOrNull ?: throw SerializationException("Expected an in-range integer")
        }

        override fun deserialize(decoder: Decoder): PositiveGeneration {
            val raw = if (decoder is JsonDecoder) decoder.positiveRevisionNumber() else decoder.decodeLong()
            val admitted = EvidenceGeneration.read(raw)
            if (admitted is Refinement.Refined) {
                val positive = from(admitted.value)
                if (positive is Refinement.Refined) return positive.value
            }
            throw SerializationException("ImpactEvidenceRevision rejected NOT_POSITIVE")
        }
    }
}

@Serializable
@SerialName("PUBLISHED")
class PublishedFields<Root>
@EvidenceCodec
constructor(
    val root: Root,
    @Serializable(with = PositiveGeneration.Codec::class) val generation: PositiveGeneration,
)
