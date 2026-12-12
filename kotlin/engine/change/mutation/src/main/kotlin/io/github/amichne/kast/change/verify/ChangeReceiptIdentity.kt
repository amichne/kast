package io.github.amichne.kast.change.verify

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat

/** The canonical content owns its identity. An identity alone cannot restore a receipt. */
@JvmInline
value class ChangeReceiptIdentity private constructor(private val encoded: String) {
    override fun toString(): String = "ChangeReceiptIdentity"

    @ReceiptRepresentation @JvmSynthetic internal fun spelling(): String = encoded

    internal companion object {
        private val shape = Regex("receipt:[0-9a-f]{64}")

        @ReceiptRepresentation @JvmSynthetic internal fun isWellFormed(raw: String): Boolean = shape.matches(raw)

        @ReceiptRepresentation
        @JvmSynthetic
        internal fun fromContent(canonical: String): ChangeReceiptIdentity {
            val bytes = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
            return ChangeReceiptIdentity("receipt:${HexFormat.of().formatHex(bytes)}")
        }
    }
}

/** Only historical persistence and the public result projection need the serial form. */
@RequiresOptIn(message = "Only approved receipt document bindings may use the encoded representation.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class ReceiptCodec

/** Owner-only methods still require a reviewed caller in the class-file scan. */
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
internal annotation class ReceiptRepresentation

object LiveReceiptEncoding {
    @ReceiptCodec fun identity(receipt: HistoricalLiveChangeReceipt): String = receipt.identity.spelling()

    @ReceiptCodec fun reference(receipt: HistoricalLiveReplaceBodyReceipt): String = receipt.freshReference.spelling()
}
