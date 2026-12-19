@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.evidence.read

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The full and compact protocol documents share order. Their file and live codecs differ. */
@Serializable
@SerialName("io.github.amichne.kast.protocol.wire.SourceSnapshotWireDocument")
data class SnapshotFields<F, C, L : Any>(
    @SerialName("canonical_root") val canonicalRoot: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(with = GenerationField.Codec::class)
    val generation: GenerationField? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("source_state") val sourceState: String? = null,
    val file: F,
    @SerialName("text_identity") val textIdentity: String,
    @SerialName("coordinate_unit") val coordinateUnit: C,
    val length: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: L? = null,
) {
    @EvidenceCodec
    fun readBasis(): DecodedBasis<L> =
        if ((generation == null) != (sourceState == null)) DecodedBasis.ConflictingOrMissing
        else decodeBasis(generation, live)
}

/** The CLI has its own published order, with the file immediately after the root. */
@Serializable
data class SnapshotOutputFields<F, L : Any>(
    @SerialName("canonical_root") val canonicalRoot: String,
    val file: F,
    @SerialName("text_identity") val textIdentity: String,
    @SerialName("coordinate_unit") val coordinateUnit: String,
    val length: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @Serializable(with = GenerationField.Codec::class)
    val generation: GenerationField? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("source_state") val sourceState: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: L? = null,
)
