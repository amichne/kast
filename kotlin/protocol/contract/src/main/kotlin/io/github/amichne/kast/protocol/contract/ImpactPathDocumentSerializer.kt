package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** The external classification is redundant evidence and must agree with every retained step. */
@Serializable
@SerialName("io.github.amichne.kast.protocol.contract.ImpactPathDocument")
private data class EncodedImpactPath(
    val producer: ImpactValueSiteReferenceDocument,
    val steps: BoundedProtocolList<ImpactPathStepDocument>,
    val representation: ImpactRepresentationEvidenceDocument,
    val terminal: ImpactPathTerminalDocument,
    val classification: ImpactPathClassificationDocument,
    val positions: BoundedProtocolList<ImpactSitePositionDocument>,
)

/** Positions present sites, so each distinct file and range appears once, starting with the producer. */
private fun ImpactPathDocument.positionsNameEachSiteOnce(): Boolean {
    val keys = positions.values.map { it.file to it.range }
    return keys.size == keys.toSet().size && keys.firstOrNull() == (producer.enclosing.file to producer.range)
}

object ImpactPathDocumentSerializer : KSerializer<ImpactPathDocument> {
    override val descriptor = EncodedImpactPath.serializer().descriptor

    override fun serialize(encoder: Encoder, value: ImpactPathDocument) =
        encoder.encodeSerializableValue(
            EncodedImpactPath.serializer(),
            EncodedImpactPath(
                producer = value.producer,
                steps = value.steps,
                representation = value.representation,
                terminal = value.terminal,
                classification = value.classification,
                positions = value.positions,
            ),
        )

    override fun deserialize(decoder: Decoder): ImpactPathDocument {
        val encoded = decoder.decodeSerializableValue(EncodedImpactPath.serializer())
        val path =
            ImpactPathDocument(
                producer = encoded.producer,
                steps = encoded.steps,
                representation = encoded.representation,
                terminal = encoded.terminal,
                positions = encoded.positions,
            )
        if (encoded.classification != path.classification)
            throw SerializationException("Path classification does not match its retained steps")
        if (!path.positionsNameEachSiteOnce())
            throw SerializationException("Path positions must name the producer and each site once")
        return path
    }
}
