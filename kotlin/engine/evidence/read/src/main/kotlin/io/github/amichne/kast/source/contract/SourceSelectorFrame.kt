package io.github.amichne.kast.source.contract

import io.github.amichne.kast.evidence.read.NormalizedReadRoot
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

private const val SOURCE_SELECTOR_TOKEN_PREFIX = "source-selector-v1"
private const val SOURCE_SELECTOR_PAYLOAD_VERSION = "source-selector-payload-v1"
private const val LIVE_SOURCE_SELECTOR_TOKEN_PREFIX = "source-selector-v2"
private const val LIVE_SOURCE_SELECTOR_PAYLOAD_VERSION = "source-selector-payload-v2"
private const val SOURCE_SELECTOR_TOKEN_PARTS = 3
private const val SOURCE_SELECTOR_TOKEN_DIGEST_LENGTH = 64
const val MAX_SOURCE_SELECTOR_TOKEN_LENGTH = 1_048_576

enum class SourceSelectorTokenFailure {
    TOKEN_TOO_LONG,
    INVALID_TOKEN_STRUCTURE,
    INVALID_PAYLOAD_ENCODING,
    PAYLOAD_DIGEST_MISMATCH,
    MALFORMED_PAYLOAD,
    SNAPSHOT_REJECTED,
    SELECTOR_REJECTED,
    SELECTOR_TOO_DEEP,
}

/** Syntactically admitted outer source-selector token. */
@JvmInline
value class SourceSelectorToken private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<SourceSelectorToken, SourceSelectorTokenFailure> {
            if (raw.length > MAX_SOURCE_SELECTOR_TOKEN_LENGTH) {
                return Refinement.Rejected(SourceSelectorTokenFailure.TOKEN_TOO_LONG)
            }
            val parts = raw.split(':')
            if (
                parts.size != SOURCE_SELECTOR_TOKEN_PARTS ||
                    parts[0] !in setOf(SOURCE_SELECTOR_TOKEN_PREFIX, LIVE_SOURCE_SELECTOR_TOKEN_PREFIX) ||
                    parts[1].isEmpty() ||
                    parts[2].length != SOURCE_SELECTOR_TOKEN_DIGEST_LENGTH ||
                    parts[2].any { it !in '0'..'9' && it !in 'a'..'f' }
            ) {
                return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_TOKEN_STRUCTURE)
            }
            return Refinement.Refined(SourceSelectorToken(raw))
        }

        /** The transport includes a revision, but callers cannot serialize a standalone generation. */
        fun frame(
            root: NormalizedReadRoot,
            revision: SemanticReadRevisionKey,
            constrained: Boolean,
            tail: List<String>,
        ): SourceSelectorToken {
            val live = revision.isLive()
            val extended = live || constrained
            val fields = buildList {
                add(if (extended) LIVE_SOURCE_SELECTOR_PAYLOAD_VERSION else SOURCE_SELECTOR_PAYLOAD_VERSION)
                if (extended) add(if (live) "live" else "published")
                add(root.spelling)
                add(revision.text())
                addAll(tail)
            }
            val payload =
                fields
                    .joinToString(separator = "") { field ->
                        "${field.length}:$field"
                    }
                    .toByteArray(StandardCharsets.UTF_8)
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
            val prefix = if (extended) LIVE_SOURCE_SELECTOR_TOKEN_PREFIX else SOURCE_SELECTOR_TOKEN_PREFIX
            val raw = "$prefix:$encoded:${sha256(payload)}"
            return when (val parsed = SourceSelectorToken.parse(raw)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> error("Issued source selector token violated its contract")
            }
        }
    }

    fun open(expected: SelectorRootRequirement): Refinement<SourceSelectorFrame, SourceSelectorTokenFailure> {
        val parts = value.split(':')
        val payloadBytes =
            try {
                Base64.getUrlDecoder().decode(parts[1])
            } catch (_: IllegalArgumentException) {
                return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_PAYLOAD_ENCODING)
            }
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes) != parts[1]) {
            return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_PAYLOAD_ENCODING)
        }
        if (sha256(payloadBytes) != parts[2]) {
            return Refinement.Rejected(SourceSelectorTokenFailure.PAYLOAD_DIGEST_MISMATCH)
        }
        val payload =
            try {
                payloadBytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_PAYLOAD_ENCODING)
            }

        val prefix = parts[0]
        val fields = SourceSelectorFieldReader(payload)
        val version = fields.readOrNull()
        if (
            (prefix == SOURCE_SELECTOR_TOKEN_PREFIX && version != SOURCE_SELECTOR_PAYLOAD_VERSION) ||
                (prefix == LIVE_SOURCE_SELECTOR_TOKEN_PREFIX && version != LIVE_SOURCE_SELECTOR_PAYLOAD_VERSION)
        ) {
            return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
        }
        val extended = version == LIVE_SOURCE_SELECTOR_PAYLOAD_VERSION
        val authorityKind = if (extended) fields.readOrNull() else "published"
        if (authorityKind !in setOf("published", "live"))
            return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
        val rootText = fields.readOrNull() ?: return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
        if (expected is SelectorRootRequirement.Exact && expected.root.spelling != rootText) {
            return Refinement.Rejected(SourceSelectorTokenFailure.SNAPSHOT_REJECTED)
        }
        val generationText =
            fields.readOrNull() ?: return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)

        val format =
            when {
                !extended -> SourceSelectorFormat.PUBLISHED
                authorityKind == "live" -> SourceSelectorFormat.LIVE
                else -> SourceSelectorFormat.SCOPED_PUBLISHED
            }
        return Refinement.Refined(SourceSelectorFrame(rootText, format, generationText, fields))
    }
}

sealed interface SelectorRootRequirement {
    data object Unspecified : SelectorRootRequirement

    data class Exact(val root: NormalizedReadRoot) : SelectorRootRequirement
}

enum class SourceSelectorFormat {
    PUBLISHED,
    SCOPED_PUBLISHED,
    LIVE,
}

/**
 * The token digest only establishes framing. The source owner still checks scope, content, file and hierarchy. Delay
 * numeric admission until that owner has read the remaining snapshot fields.
 */
class SourceSelectorFrame
internal constructor(
    val root: String,
    val format: SourceSelectorFormat,
    private val revision: String,
    val fields: SourceSelectorFieldReader,
) {
    fun matchesLive(key: SemanticReadRevisionKey): Boolean =
        format == SourceSelectorFormat.LIVE && key.isLive() && key.text() == revision

    fun admitPublished(): Refinement<EvidenceGeneration, SourceSelectorTokenFailure> {
        if (format == SourceSelectorFormat.LIVE)
            return Refinement.Rejected(SourceSelectorTokenFailure.SNAPSHOT_REJECTED)
        val raw =
            revision.toCanonicalLongOrNull() ?: return Refinement.Rejected(SourceSelectorTokenFailure.SNAPSHOT_REJECTED)
        return when (val result = EvidenceGeneration.read(raw)) {
            is Refinement.Refined -> result
            is Refinement.Rejected -> Refinement.Rejected(SourceSelectorTokenFailure.SNAPSHOT_REJECTED)
        }
    }
}

class SourceSelectorFieldReader(private val payload: String) {
    private var cursor: Int = 0

    val exhausted: Boolean
        get() = cursor == payload.length

    fun take(): Refinement<String, SourceSelectorTokenFailure> {
        val field = readOrNull() ?: return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
        return Refinement.Refined(field)
    }

    @JvmSynthetic
    internal fun readOrNull(): String? {
        if (cursor >= payload.length) return null
        val lengthStart = cursor
        while (cursor < payload.length && payload[cursor].isDigit()) cursor += 1
        if (cursor == lengthStart || cursor >= payload.length || payload[cursor] != ':') return null
        val lengthText = payload.substring(lengthStart, cursor)
        val length = lengthText.toCanonicalIntOrNull() ?: return null
        cursor += 1
        val end = cursor.toLong() + length.toLong()
        if (end > payload.length.toLong()) return null
        val value = payload.substring(cursor, end.toInt())
        cursor = end.toInt()
        return value
    }
}

private fun String.toCanonicalIntOrNull(): Int? =
    if (isEmpty() || (length > 1 && first() == '0') || any { !it.isDigit() }) null else toIntOrNull()

private fun String.toCanonicalLongOrNull(): Long? =
    if (isEmpty() || (length > 1 && first() == '0') || any { !it.isDigit() }) null else toLongOrNull()

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(separator = "") { byte ->
        (byte.toInt() and 0xff).toString(16).padStart(2, '0')
    }
