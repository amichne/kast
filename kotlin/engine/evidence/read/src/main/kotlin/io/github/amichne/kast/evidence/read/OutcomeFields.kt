package io.github.amichne.kast.evidence.read

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Keep the result and live-document serializers with the protocol that interprets those fields. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("complete")
class CompleteFields<R, L : Any>(
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(with = GenerationField.Codec::class)
    private val generation: GenerationField? = null,
    val result: R,
    @EncodeDefault(EncodeDefault.Mode.NEVER) private val live: L? = null,
) {
    @EvidenceCodec fun readBasis(): DecodedBasis<L> = decodeBasis(generation, live)
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@SerialName("qualified")
class QualifiedFields<R, Q, L : Any>(
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(with = GenerationField.Codec::class)
    private val generation: GenerationField? = null,
    val result: R,
    val qualification: Q,
    @EncodeDefault(EncodeDefault.Mode.NEVER) private val live: L? = null,
) {
    @EvidenceCodec fun readBasis(): DecodedBasis<L> = decodeBasis(generation, live)
}
