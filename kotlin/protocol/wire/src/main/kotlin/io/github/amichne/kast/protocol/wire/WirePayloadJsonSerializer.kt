package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.CompleteFields
import io.github.amichne.kast.evidence.read.QualifiedFields
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement

/** Payload parser failures keep the role established by the generated envelope body. */
internal class WirePayloadDecodingException(val role: WireValueRole) : SerializationException("Wire payload rejected")

internal sealed class WirePayloadJsonSerializer(private val role: WireValueRole) : KSerializer<JsonElement> {
    private val delegate = JsonElement.serializer()
    override val descriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): JsonElement =
        try {
            delegate.deserialize(decoder)
        } catch (_: SerializationException) {
            throw WirePayloadDecodingException(role)
        }

    override fun serialize(encoder: Encoder, value: JsonElement) = delegate.serialize(encoder, value)
}

internal object WireRequestJsonSerializer : WirePayloadJsonSerializer(WireValueRole.REQUEST)

internal object WireResultJsonSerializer : WirePayloadJsonSerializer(WireValueRole.RESULT)

internal object WireRejectionJsonSerializer : WirePayloadJsonSerializer(WireValueRole.REJECTION)

internal object CompleteWireSerializer : KSerializer<WireBodyDocument.Complete> {
    private val fields = CompleteFields.serializer(WireResultJsonSerializer, LiveEvidenceDocument.serializer())
    override val descriptor = fields.descriptor

    override fun deserialize(decoder: Decoder): WireBodyDocument.Complete =
        with(fields.deserialize(decoder)) { WireBodyDocument.Complete(generation, result, live) }

    override fun serialize(encoder: Encoder, value: WireBodyDocument.Complete) =
        fields.serialize(encoder, CompleteFields(value.generation, value.result, value.live))
}

internal object QualifiedWireSerializer : KSerializer<WireBodyDocument.Qualified> {
    private val fields =
        QualifiedFields.serializer(WireResultJsonSerializer, JsonElement.serializer(), LiveEvidenceDocument.serializer())
    override val descriptor = fields.descriptor

    override fun deserialize(decoder: Decoder): WireBodyDocument.Qualified =
        with(fields.deserialize(decoder)) { WireBodyDocument.Qualified(generation, result, qualification, live) }

    override fun serialize(encoder: Encoder, value: WireBodyDocument.Qualified) =
        fields.serialize(encoder, QualifiedFields(value.generation, value.result, value.qualification, value.live))
}
