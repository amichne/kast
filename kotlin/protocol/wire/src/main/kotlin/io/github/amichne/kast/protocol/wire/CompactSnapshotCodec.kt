package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.SnapshotFields
import io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint
import io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SealedSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Preserve the compact schema's public name, file refinement and length bound. */
@OptIn(SealedSerializationApi::class)
internal object CompactSnapshotCodec : KSerializer<CompactSourceSnapshotDocument> {
    private val fields =
        SnapshotFields.serializer(
            WorkspaceFileSerializer,
            SourceCoordinateUnitWireDocument.serializer(),
            CompactSourceLiveDocument.serializer(),
        )

    override val descriptor: SerialDescriptor =
        object : SerialDescriptor by fields.descriptor {
            override val serialName = "io.github.amichne.kast.protocol.wire.CompactSourceSnapshotDocument"

            override fun getElementAnnotations(index: Int): List<Annotation> {
                val existing = fields.descriptor.getElementAnnotations(index)
                return if (getElementName(index) == "length") existing + ProtocolIntegerConstraint(minimum = 0)
                else existing
            }
        }

    override fun deserialize(decoder: Decoder): CompactSourceSnapshotDocument =
        with(fields.deserialize(decoder)) {
            CompactSourceSnapshotDocument(
                canonicalRoot,
                generation,
                sourceState,
                file,
                textIdentity,
                coordinateUnit,
                length,
                live,
            )
        }

    override fun serialize(encoder: Encoder, value: CompactSourceSnapshotDocument) =
        with(value) {
            fields.serialize(
                encoder,
                SnapshotFields(
                    canonicalRoot,
                    generation,
                    sourceState,
                    file,
                    textIdentity,
                    coordinateUnit,
                    length,
                    live,
                ),
            )
        }
}
