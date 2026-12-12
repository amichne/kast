@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.evidence.read.PublishedFields
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SealedSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Retain the positive-integer schema while the evidence owner encodes the publication as one record. */
@OptIn(SealedSerializationApi::class)
internal object ImpactPublicationSerializer : KSerializer<ImpactSemanticBasisDocument.Published> {
    private val fields = PublishedFields.serializer(ProtocolText.serializer())
    private val revision = constrainedIntegerDescriptor("ImpactEvidenceRevision", PrimitiveKind.LONG, 1)
    override val descriptor: SerialDescriptor =
        object : SerialDescriptor by fields.descriptor {
            override fun getElementDescriptor(index: Int): SerialDescriptor =
                if (getElementName(index) == "generation") revision else fields.descriptor.getElementDescriptor(index)
        }

    override fun serialize(encoder: Encoder, value: ImpactSemanticBasisDocument.Published) =
        fields.serialize(encoder, PublishedFields(value.root, value.generation))

    override fun deserialize(decoder: Decoder): ImpactSemanticBasisDocument.Published =
        with(fields.deserialize(decoder)) { ImpactSemanticBasisDocument.Published(root, generation) }
}
