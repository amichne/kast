package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import java.security.MessageDigest
import java.util.HexFormat

private const val JSON_UNICODE_ESCAPE_BYTES = 6L

/**
 * A revision can contribute to a preimage, ordering or byte charge without becoming a scalar API. Keep the original
 * field lengths and encoding, including when one proof is nested inside another.
 */
@JvmInline
value class CanonicalMaterial private constructor(private val content: String) : Comparable<CanonicalMaterial> {
    val length: Int
        get() = content.length

    fun utf8Size(): Long = content.toByteArray(Charsets.UTF_8).size.toLong()

    /** Same conservative JSON charge as a bare text field, counted in UTF-16 units. */
    fun projectedJsonTextBytes(): Long = content.sumOf { character ->
        when {
            character == '"' || character == '\\' -> 2L
            character in ' '..'~' -> 1L
            else -> JSON_UNICODE_ESCAPE_BYTES
        }
    }

    fun sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))

    fun sha256Hex(): String = HexFormat.of().formatHex(sha256())

    override fun compareTo(other: CanonicalMaterial): Int = content.compareTo(other.content).compareTo(0)

    override fun toString(): String = "CanonicalMaterial"

    @EvidenceRepresentation @JvmSynthetic internal fun text(): String = content

    companion object {
        @EvidenceRepresentation
        @JvmSynthetic
        internal fun written(content: String): CanonicalMaterial = CanonicalMaterial(content)

        fun build(write: CanonicalWriter.() -> Unit): CanonicalMaterial = CanonicalWriter().apply(write).finish()
    }
}

/** Write-only. The caller chooses the framing already defined by its domain. */
class CanonicalWriter internal constructor() {
    private val content = StringBuilder()

    @IgnorableReturnValue fun append(value: String): CanonicalWriter = apply { content.append(value) }

    @IgnorableReturnValue fun append(value: Char): CanonicalWriter = apply { content.append(value) }

    @IgnorableReturnValue fun append(value: Int): CanonicalWriter = apply { content.append(value) }

    @IgnorableReturnValue fun append(value: Long): CanonicalWriter = apply { content.append(value) }

    @EvidenceCodec
    @IgnorableReturnValue
    fun append(value: SemanticReadRevisionKey): CanonicalWriter = append(value.text())

    @IgnorableReturnValue fun append(value: CanonicalMaterial): CanonicalWriter = append(value.text())

    fun utf8Field(value: String) {
        append(value.toByteArray(Charsets.UTF_8).size).append(':').append(value)
    }

    @EvidenceCodec fun utf8Field(value: SemanticReadRevisionKey) = utf8Field(value.text())

    fun utf8Field(value: CanonicalMaterial) = utf8Field(value.text())

    fun utf16Field(value: String) {
        append(value.length).append(':').append(value)
    }

    @EvidenceCodec fun utf16Field(value: SemanticReadRevisionKey) = utf16Field(value.text())

    fun utf16Field(value: CanonicalMaterial) = utf16Field(value.text())

    @JvmSynthetic internal fun finish(): CanonicalMaterial = CanonicalMaterial.written(content.toString())
}
