package io.github.amichne.kast.source.contract

import io.github.amichne.kast.evidence.read.EvidenceCodec
import io.github.amichne.kast.evidence.read.NormalizedReadRoot
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat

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
            val parts = raw.split(':', limit = SOURCE_SELECTOR_TOKEN_PARTS + 1)
            if (parts.size != SOURCE_SELECTOR_TOKEN_PARTS) {
                return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_TOKEN_STRUCTURE)
            }
            val (prefix, payload, digest) = parts
            if (
                prefix !in setOf(SOURCE_SELECTOR_TOKEN_PREFIX, LIVE_SOURCE_SELECTOR_TOKEN_PREFIX) ||
                    payload.isEmpty() ||
                    !digest.isCanonicalDigest()
            ) {
                return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_TOKEN_STRUCTURE)
            }
            return Refinement.Refined(SourceSelectorToken(raw))
        }

        private fun String.isCanonicalDigest() =
            length == SOURCE_SELECTOR_TOKEN_DIGEST_LENGTH && all { it in '0'..'9' || it in 'a'..'f' }

        /** The transport includes a revision, but callers cannot serialize a standalone generation. */
        @EvidenceCodec
        fun frame(
            root: NormalizedReadRoot,
            revision: SemanticReadRevisionKey,
            snapshot: SourceSelectorSnapshotFields,
            hierarchy: List<String>,
        ): SourceSelectorToken {
            val live = revision.isLive()
            val extended = snapshot.scope is SourceSelectorScopeField.Encoded
            require(!live || extended) { "A live selector must retain its scope" }
            require(hierarchy.isNotEmpty()) { "Missing selector hierarchy" }
            val version = if (extended) LIVE_SOURCE_SELECTOR_PAYLOAD_VERSION else SOURCE_SELECTOR_PAYLOAD_VERSION
            val authority = if (live) "live" else "published"
            val fields = buildList {
                add(version)
                if (extended) add(authority)
                add(root.spelling)
                add(revision.text())
                add(snapshot.state)
                add(snapshot.file)
                add(snapshot.textIdentity)
                add(snapshot.length)
                if (snapshot.scope is SourceSelectorScopeField.Encoded) add(snapshot.scope.document)
                addAll(hierarchy)
            }
            return encodeFields(extended, fields)
        }

        private fun encodeFields(extended: Boolean, fields: List<String>): SourceSelectorToken {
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

    @EvidenceCodec
    fun open(expected: SelectorRootRequirement): Refinement<SourceSelectorFrame, SourceSelectorTokenFailure> {
        val (prefix, encoded, digest) = value.split(':')
        val payload =
            when (val decoded = decodePayload(encoded, digest)) {
                is Refinement.Rejected -> return decoded
                is Refinement.Refined -> decoded.value
            }
        return SourceSelectorFieldReader(payload).openFrame(prefix, expected)
    }
}

private fun decodePayload(encoded: String, digest: String): Refinement<String, SourceSelectorTokenFailure> {
    val payloadBytes =
        try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_PAYLOAD_ENCODING)
        }
    if (Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes) != encoded) {
        return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_PAYLOAD_ENCODING)
    }
    if (sha256(payloadBytes) != digest) {
        return Refinement.Rejected(SourceSelectorTokenFailure.PAYLOAD_DIGEST_MISMATCH)
    }
    val payload =
        try {
            payloadBytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return Refinement.Rejected(SourceSelectorTokenFailure.INVALID_PAYLOAD_ENCODING)
        }

    return Refinement.Refined(payload)
}

private fun SourceSelectorFieldReader.openFrame(
    prefix: String,
    expected: SelectorRootRequirement,
): Refinement<SourceSelectorFrame, SourceSelectorTokenFailure> {
    val extended = prefix == LIVE_SOURCE_SELECTOR_TOKEN_PREFIX
    val version = if (extended) LIVE_SOURCE_SELECTOR_PAYLOAD_VERSION else SOURCE_SELECTOR_PAYLOAD_VERSION
    if (readOrNull() != version) return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
    val authorityKind = if (extended) readOrNull() else "published"
    if (authorityKind !in setOf("published", "live"))
        return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
    val rootText = readOrNull() ?: return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
    if (expected is SelectorRootRequirement.Exact && expected.root.spelling != rootText) {
        return Refinement.Rejected(SourceSelectorTokenFailure.SNAPSHOT_REJECTED)
    }
    val generationText = readOrNull() ?: return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)

    val format =
        when {
            !extended -> SourceSelectorFormat.PUBLISHED
            authorityKind == "live" -> SourceSelectorFormat.LIVE
            else -> SourceSelectorFormat.SCOPED_PUBLISHED
        }
    val snapshot = snapshot(extended) ?: return Refinement.Rejected(SourceSelectorTokenFailure.MALFORMED_PAYLOAD)
    return Refinement.Refined(SourceSelectorFrame(rootText, format, generationText, snapshot, this))
}

/** The source owner validates these untrusted fields against its current workspace and scope. */
class SourceSelectorSnapshotFields(
    val state: String,
    val file: String,
    val textIdentity: String,
    val length: String,
    val scope: SourceSelectorScopeField,
)

sealed interface SourceSelectorScopeField {
    data object Absent : SourceSelectorScopeField

    data class Encoded(val document: String) : SourceSelectorScopeField
}

private fun SourceSelectorFieldReader.snapshot(extended: Boolean): SourceSelectorSnapshotFields? {
    val state = readOrNull() ?: return null
    val file = readOrNull() ?: return null
    val identity = readOrNull() ?: return null
    val length = readOrNull() ?: return null
    val scope =
        if (extended) SourceSelectorScopeField.Encoded(readOrNull() ?: return null) else SourceSelectorScopeField.Absent
    return SourceSelectorSnapshotFields(state, file, identity, length, scope)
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
 * numeric admission until that owner has received a complete snapshot header and admitted the root.
 */
class SourceSelectorFrame
internal constructor(
    val root: String,
    val format: SourceSelectorFormat,
    private val revision: String,
    val snapshot: SourceSelectorSnapshotFields,
    val fields: SourceSelectorFieldReader,
) {
    fun matchesLive(key: SemanticReadRevisionKey): Boolean =
        format == SourceSelectorFormat.LIVE && key.isLive() && key.text() == revision

    @EvidenceCodec
    fun admitPublished(admittedRoot: NormalizedReadRoot): Refinement<EvidenceGeneration, SourceSelectorTokenFailure> {
        if (format == SourceSelectorFormat.LIVE || admittedRoot.spelling != root)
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

private fun String.isCanonicalDecimal(): Boolean {
    if (isEmpty() || (length > 1 && first() == '0')) return false
    return all { it in '0'..'9' }
}

private fun String.toCanonicalIntOrNull(): Int? = if (isCanonicalDecimal()) toIntOrNull() else null

private fun String.toCanonicalLongOrNull(): Long? = if (isCanonicalDecimal()) toLongOrNull() else null

private fun sha256(bytes: ByteArray): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
