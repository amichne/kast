package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import java.security.MessageDigest
import java.util.HexFormat

/**
 * A revision can contribute to a preimage, ordering or byte charge without becoming a scalar API.
 * Keep the original field lengths and encoding, including when one proof is nested inside another.
 */
@JvmInline
value class CanonicalMaterial internal constructor(private val content: String) : Comparable<CanonicalMaterial> {
    val length: Int
        get() = content.length

    fun utf8Size(): Long = content.toByteArray(Charsets.UTF_8).size.toLong()

    /** Same conservative JSON charge as a bare text field, counted in UTF-16 units. */
    fun projectedJsonTextBytes(): Long = content.sumOf { character ->
        when {
            character == '"' || character == '\\' -> 2L
            character in ' '..'~' -> 1L
            else -> 6L
        }
    }

    fun sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))

    fun sha256Hex(): String = HexFormat.of().formatHex(sha256())

    override fun compareTo(other: CanonicalMaterial): Int = content.compareTo(other.content)

    override fun toString(): String = "CanonicalMaterial"

    @JvmSynthetic
    internal fun text(): String = content

    companion object {
        fun build(write: CanonicalWriter.() -> Unit): CanonicalMaterial = CanonicalWriter().apply(write).finish()
    }
}

/** Write-only. The caller chooses the framing already defined by its domain. */
class CanonicalWriter internal constructor() {
    private val content = StringBuilder()

    fun append(value: String): CanonicalWriter = apply { content.append(value) }

    fun append(value: Char): CanonicalWriter = apply { content.append(value) }

    fun append(value: Int): CanonicalWriter = apply { content.append(value) }

    fun append(value: Long): CanonicalWriter = apply { content.append(value) }

    fun append(value: SemanticReadRevisionKey): CanonicalWriter = append(value.text())

    fun append(value: CanonicalMaterial): CanonicalWriter = append(value.text())

    fun utf8Field(value: String) {
        append(value.toByteArray(Charsets.UTF_8).size).append(':').append(value)
    }

    fun utf8Field(value: SemanticReadRevisionKey) = utf8Field(value.text())

    fun utf8Field(value: CanonicalMaterial) = utf8Field(value.text())

    fun utf16Field(value: String) {
        append(value.length).append(':').append(value)
    }

    fun utf16Field(value: SemanticReadRevisionKey) = utf16Field(value.text())

    fun utf16Field(value: CanonicalMaterial) = utf16Field(value.text())

    @JvmSynthetic
    internal fun finish(): CanonicalMaterial = CanonicalMaterial(content.toString())
}
