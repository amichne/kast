package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The basis of one site as a page presents it. A page states its live basis once, so a site on that basis carries the
 * `LIVE` type alone; a site on any other basis carries all of its own fields.
 */
@Serializable(with = ImpactSiteBasisViewSerializer::class)
internal sealed interface ImpactSiteBasisView {
    /** The site is on the live basis that its page states once. */
    data object Stated : ImpactSiteBasisView

    /** The site is on a basis other than the one its page states. */
    data class Own(val basis: ImpactSemanticBasisDocument) : ImpactSiteBasisView
}

/** The basis that a report prints on its site: none for a site on the stated basis. */
internal fun ImpactSiteBasisView.own(): ImpactSemanticBasisDocument? =
    when (this) {
        ImpactSiteBasisView.Stated -> null
        is ImpactSiteBasisView.Own -> basis
    }

/** Reads a stated reference by its exact shape, and any other basis through the contract serializer. */
internal object ImpactSiteBasisViewSerializer : KSerializer<ImpactSiteBasisView> {
    private val contract = ImpactSemanticBasisDocument.serializer()

    override val descriptor: SerialDescriptor = contract.descriptor

    override fun deserialize(decoder: Decoder): ImpactSiteBasisView {
        val json = decoder as? JsonDecoder ?: throw SerializationException("A site basis is read from JSON only")
        val element = json.decodeJsonElement()
        return if (element is JsonObject && element.isStatedReference()) ImpactSiteBasisView.Stated
        else ImpactSiteBasisView.Own(json.json.decodeFromJsonElement(contract, element))
    }

    override fun serialize(encoder: Encoder, value: ImpactSiteBasisView): Unit =
        throw SerializationException("A report prints a site basis as its document, never as this view")

    /** The exact reference that a page writes for a site on its stated live basis: the `LIVE` type and no field. */
    private fun JsonObject.isStatedReference(): Boolean =
        keys == setOf(TYPE) && (getValue(TYPE) as? JsonPrimitive)?.takeIf { it.isString }?.content == LIVE

    private const val TYPE = "type"
    private const val LIVE = "LIVE"
}
