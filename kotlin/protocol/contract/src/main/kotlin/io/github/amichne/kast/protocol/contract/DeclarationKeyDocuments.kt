package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.DeclarationKeyFailure
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

enum class DeclarationKeyDocumentFailure {
    MALFORMED,
    UNSUPPORTED_VERSION,
    UNKNOWN_KIND,
    INVALID_QUALIFIED_NAME,
    INVALID_SIGNATURE,
}

/** The text of an admitted [DeclarationKey]. It names a declaration without a location or a snapshot. */
@JvmInline
@Serializable(with = DeclarationKeyDocumentSerializer::class)
value class DeclarationKeyDocument private constructor(val value: String) {
    companion object {
        fun from(key: DeclarationKey): DeclarationKeyDocument = DeclarationKeyDocument(key.value)

        fun parse(raw: String): Refinement<DeclarationKeyDocument, DeclarationKeyDocumentFailure> =
            when (val parsed = DeclarationKey.parse(raw)) {
                is Refinement.Refined -> Refinement.Refined(from(parsed.value))
                is Refinement.Rejected -> Refinement.Rejected(parsed.failure.document())
            }
    }
}

internal object DeclarationKeyDocumentSerializer : KSerializer<DeclarationKeyDocument> {
    override val descriptor = PrimitiveSerialDescriptor("DeclarationKeyDocument", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: DeclarationKeyDocument) = encoder.encodeString(value.value)

    override fun deserialize(decoder: Decoder): DeclarationKeyDocument =
        when (val parsed = DeclarationKeyDocument.parse(decoder.decodeString())) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> throw SerializationException("Declaration key rejected: ${parsed.failure}")
        }
}

internal fun DeclarationKeyFailure.document(): DeclarationKeyDocumentFailure =
    when (this) {
        DeclarationKeyFailure.MALFORMED -> DeclarationKeyDocumentFailure.MALFORMED
        DeclarationKeyFailure.UNSUPPORTED_VERSION -> DeclarationKeyDocumentFailure.UNSUPPORTED_VERSION
        DeclarationKeyFailure.UNKNOWN_KIND -> DeclarationKeyDocumentFailure.UNKNOWN_KIND
        DeclarationKeyFailure.INVALID_QUALIFIED_NAME -> DeclarationKeyDocumentFailure.INVALID_QUALIFIED_NAME
        DeclarationKeyFailure.INVALID_SIGNATURE -> DeclarationKeyDocumentFailure.INVALID_SIGNATURE
    }

/** Why a declaration has no key. */
@Serializable
enum class DeclarationKeyAbsenceDocument {
    LOCAL_DECLARATION,
    LIBRARY_DECLARATION,
    NOT_AUTHORED_SOURCE,
    UNSUPPORTED_SIGNATURE,
}

/** The answer to a selected `KEY` field. A declaration without a key says so. */
@Serializable
sealed interface QuerySymbolKeyDocument {
    @Serializable
    @SerialName("AVAILABLE")
    data class Available(val value: DeclarationKeyDocument) : QuerySymbolKeyDocument

    @Serializable
    @SerialName("UNAVAILABLE")
    data class Unavailable(val reason: DeclarationKeyAbsenceDocument) : QuerySymbolKeyDocument
}

@Serializable
enum class DeclarationKeyRejectionReason {
    /** No declaration has the key. */
    NOT_FOUND,
    /** Several declarations have the key. A narrower scope selects one. */
    AMBIGUOUS,
    /** The search did not read every declaration, so it proves neither one match nor none. */
    SEARCH_INCOMPLETE,
    /**
     * The search ended, and the compiler gives no key to a library function with this name. The function of the key can
     * be this one, or this one can be another copy of it.
     */
    DECLARATION_WITHOUT_KEY,
    /** The key names a library function, and the scope selects workspace source, which declares none. */
    SCOPE_WITHOUT_LIBRARIES,
}

/**
 * One declaration that a rejected key could mean. A `LOCATION` source with this file and offset selects it, except when
 * the file is a class file of a library.
 */
@Serializable
data class DeclarationKeyCandidateDocument(
    val key: DeclarationKeyDocument,
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val offset: ProtocolOffset,
)
