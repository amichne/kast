@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.LiveReadEvidence
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual

/** Whether this site basis is the exact live read that [evidence] records: same root, Host, epoch, view and version. */
fun ImpactSemanticBasisDocument.Live.isEvidence(evidence: LiveReadEvidence): Boolean =
    root.value == evidence.workspaceRoot &&
        host.value == evidence.host.toString() &&
        epoch.value == evidence.epoch &&
        referenceVersion.value == evidence.version &&
        when (contentView) {
            ImpactContentViewDocument.SAVED_PSI_COMMITTED ->
                evidence.contentView == LiveReadContentView.SAVED_PSI_COMMITTED
        }

/**
 * The live basis that one presented document states once, beside its rows. A site basis equal to it is presented as
 * `{"type":"LIVE"}`, which refers to that statement; any other basis keeps every field. The wire binds no statement, so
 * its bases do not change.
 */
class PresentedLiveBasis private constructor(private val evidence: LiveReadEvidence) {
    /** Binds this statement to one JSON configuration. */
    fun serializersModule(): SerializersModule = SerializersModule { contextual(Binding(this@PresentedLiveBasis)) }

    /** Carries the statement to each live basis serializer. The statement itself is never a serialized value. */
    private class Binding(val basis: PresentedLiveBasis) : KSerializer<PresentedLiveBasis> {
        override val descriptor: SerialDescriptor =
            PrimitiveSerialDescriptor("$SERIAL_PACKAGE.PresentedLiveBasis", PrimitiveKind.STRING)

        override fun serialize(encoder: Encoder, value: PresentedLiveBasis): Unit = unsupported()

        override fun deserialize(decoder: Decoder): PresentedLiveBasis = unsupported()

        private fun unsupported(): Nothing = throw SerializationException("A stated basis is not a document value")
    }

    companion object {
        /** The caller states [evidence] in the same document, so a reference to it stays resolvable. */
        fun stated(evidence: LiveReadEvidence): PresentedLiveBasis = PresentedLiveBasis(evidence)

        internal fun states(encoder: Encoder, basis: ImpactSemanticBasisDocument.Live): Boolean =
            when (val bound = encoder.serializersModule.getContextual(PresentedLiveBasis::class)) {
                is Binding -> basis.isEvidence(bound.basis.evidence)
                else -> false
            }
    }
}

/** Keeps the generated shape; a basis that the document already states is written as its discriminator alone. */
internal object ImpactLiveBasisSerializer : KSerializer<ImpactSemanticBasisDocument.Live> {
    private val generated = ImpactSemanticBasisDocument.Live.generatedSerializer()

    override val descriptor: SerialDescriptor = generated.descriptor

    override fun serialize(encoder: Encoder, value: ImpactSemanticBasisDocument.Live) =
        if (PresentedLiveBasis.states(encoder, value)) encoder.beginStructure(descriptor).endStructure(descriptor)
        else generated.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): ImpactSemanticBasisDocument.Live = generated.deserialize(decoder)
}

private const val SERIAL_PACKAGE = "io.github.amichne.kast.protocol.contract"
