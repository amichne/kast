package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A normalized workspace-relative pack path: `/`-separated, without `.`, `..`, or empty segments. */
@JvmInline
value class CallbackEffectPackPath private constructor(val value: String) : Comparable<CallbackEffectPackPath> {
    override fun compareTo(other: CallbackEffectPackPath): Int = value.compareTo(other.value)

    companion object {
        fun parse(raw: String): Refinement<CallbackEffectPackPath, CallbackEffectPatternFailure> =
            when (val segments = relativeSegments(raw)) {
                is Refinement.Rejected -> segments
                is Refinement.Refined ->
                    if (segments.value.any { segment -> segment.any { it in GLOB_CHARACTERS } })
                        Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
                    else Refinement.Refined(CallbackEffectPackPath(raw))
            }
    }
}

enum class CallbackEffectPatternFailure {
    OUTSIDE_WORKSPACE,
    INVALID,
}

/**
 * A manifest entry admitted as workspace-relative. [base] is the longest literal directory prefix; expansion walks only
 * under it and matches the remaining segments with `*`, `?`, and `**`.
 */
class CallbackEffectPackGlob
private constructor(val pattern: CallbackEffectPackPatternDocument, val segments: List<String>) {
    val base: List<String>
        get() = segments.dropLast(1).takeWhile { segment -> segment.none { it in GLOB_CHARACTERS } }

    /** Whether [path] matches every segment of this glob. */
    fun matches(path: CallbackEffectPackPath): Boolean = matchSegments(segments, path.value.split('/'))

    companion object {
        fun parse(
            pattern: CallbackEffectPackPatternDocument
        ): Refinement<CallbackEffectPackGlob, CallbackEffectPatternFailure> =
            when (val segments = relativeSegments(pattern.value)) {
                is Refinement.Rejected -> segments
                is Refinement.Refined ->
                    if (segments.value.any { it.contains("**") && it != "**" } || segments.value.last() == "**")
                        Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
                    else Refinement.Refined(CallbackEffectPackGlob(pattern, segments.value))
            }
    }
}

/** Where a document came from, so that every failure names its file. */
sealed interface CallbackEffectDocumentSource {
    data object Manifest : CallbackEffectDocumentSource

    data class Pack(val path: CallbackEffectPackPath) : CallbackEffectDocumentSource
}

/** Every way the declared packs can fail to load. Any of them rejects the query; Kast never runs without a pack. */
sealed interface CallbackEffectPackFailure {
    data object ManifestMissing : CallbackEffectPackFailure

    data class Unreadable(val source: CallbackEffectDocumentSource) : CallbackEffectPackFailure

    data class Oversized(val source: CallbackEffectDocumentSource) : CallbackEffectPackFailure

    data class MalformedDocument(val source: CallbackEffectDocumentSource) : CallbackEffectPackFailure

    data class UnknownFormat(val source: CallbackEffectDocumentSource) : CallbackEffectPackFailure

    data class InvalidPattern(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    data class OutsideWorkspace(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    data class UnmatchedPattern(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    /** The directory a pattern names could not be listed. */
    data class PatternUnreadable(val pattern: CallbackEffectPackPatternDocument) : CallbackEffectPackFailure

    data object TooManyPacks : CallbackEffectPackFailure

    data class DuplicatePackId(
        val pack: CallbackEffectPackIdDocument,
        val first: CallbackEffectPackPath,
        val second: CallbackEffectPackPath,
    ) : CallbackEffectPackFailure

    data class DuplicateRuleId(val pack: CallbackEffectPackIdDocument, val rule: CallbackEffectRuleIdDocument) :
        CallbackEffectPackFailure

    data class UnknownPackId(val pack: CallbackEffectPackIdDocument) : CallbackEffectPackFailure
}

/** The packs a query applies. Without a selection, a query reads no pack file at all. */
sealed interface CallbackEffectPackSelection {
    data object All : CallbackEffectPackSelection

    class Named private constructor(val ids: List<CallbackEffectPackIdDocument>) : CallbackEffectPackSelection {
        override fun equals(other: Any?): Boolean = other is Named && ids == other.ids

        override fun hashCode(): Int = ids.hashCode()

        companion object {
            /** Sorted and distinct; an empty selection is not a selection. */
            fun of(ids: List<CallbackEffectPackIdDocument>): Refinement<Named, CallbackEffectPrimitiveFailure> =
                if (ids.isEmpty()) Refinement.Rejected(CallbackEffectPrimitiveFailure.EMPTY)
                else Refinement.Refined(Named(ids.distinct().sortedBy { it.value }))
        }
    }
}

/** The SHA-256 of a pack file's exact bytes. */
@JvmInline
@kotlinx.serialization.Serializable(with = CallbackEffectPackDigestSerializer::class)
value class CallbackEffectPackDigest private constructor(val value: String) {
    companion object {
        fun of(bytes: ByteArray): CallbackEffectPackDigest =
            CallbackEffectPackDigest(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))

        fun parse(raw: String): Refinement<CallbackEffectPackDigest, CallbackEffectPrimitiveFailure> =
            if (raw.length == SHA256_HEX_LENGTH && raw.all { it in '0'..'9' || it in 'a'..'f' })
                Refinement.Refined(CallbackEffectPackDigest(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.INVALID_IDENTIFIER)
    }
}

internal object CallbackEffectPackDigestSerializer :
    RefiningStringSerializer<CallbackEffectPackDigest>(
        "CallbackEffectPackDigest",
        SHA256_HEX_LENGTH,
        SHA256_HEX_LENGTH,
        "^[0-9a-f]{64}$",
    ) {
    override fun raw(value: CallbackEffectPackDigest): String = value.value

    override fun refine(raw: String): Refinement<CallbackEffectPackDigest, *> = CallbackEffectPackDigest.parse(raw)
}

/** One admitted pack with the identity of the bytes it was decoded from. */
class AdmittedCallbackEffectPack
internal constructor(
    val path: CallbackEffectPackPath,
    val digest: CallbackEffectPackDigest,
    val document: CallbackEffectPackDocument,
) {
    val id: CallbackEffectPackIdDocument
        get() = document.pack.id
}

/** The selected packs, sorted by id, with unique pack ids and unique rule ids within each pack. */
class AdmittedCallbackEffectPacks internal constructor(val packs: List<AdmittedCallbackEffectPack>)

/** One file read at the effect boundary. */
sealed interface CallbackEffectFileRead {
    class Found(val bytes: ByteArray) : CallbackEffectFileRead

    data object Missing : CallbackEffectFileRead

    data object Unreadable : CallbackEffectFileRead

    data object Oversized : CallbackEffectFileRead
}

/** One glob expansion at the effect boundary. */
sealed interface CallbackEffectGlobExpansion {
    /** Every regular file under the glob's base that matches it; may be empty. */
    data class Matched(val paths: List<CallbackEffectPackPath>) : CallbackEffectGlobExpansion

    /** A match resolved, through a link, to a file outside the workspace root. */
    data object OutsideWorkspace : CallbackEffectGlobExpansion

    data object Unreadable : CallbackEffectGlobExpansion
}

/** The only effects pack ingress needs, all relative to one workspace root. */
interface CallbackEffectPackFiles {
    fun manifest(): CallbackEffectFileRead

    fun expand(glob: CallbackEffectPackGlob): CallbackEffectGlobExpansion

    fun read(path: CallbackEffectPackPath): CallbackEffectFileRead
}

/** Loads the manifest, expands its globs in sorted order, admits each pack, and applies the selection. */
object CallbackEffectPackIngress {
    private val strict = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = true
    }
    private val probe = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun load(
        files: CallbackEffectPackFiles,
        selection: CallbackEffectPackSelection,
    ): Refinement<AdmittedCallbackEffectPacks, CallbackEffectPackFailure> {
        val manifest =
            when (val read = files.manifest()) {
                is CallbackEffectFileRead.Found ->
                    when (
                        val decoded =
                            decode(
                                read.bytes,
                                CallbackEffectDocumentSource.Manifest,
                                CallbackEffectPackManifestDocument.serializer(),
                            )
                    ) {
                        is Refinement.Refined -> decoded.value
                        is Refinement.Rejected -> return decoded
                    }
                CallbackEffectFileRead.Missing -> return Refinement.Rejected(CallbackEffectPackFailure.ManifestMissing)
                CallbackEffectFileRead.Unreadable ->
                    return Refinement.Rejected(
                        CallbackEffectPackFailure.Unreadable(CallbackEffectDocumentSource.Manifest)
                    )
                CallbackEffectFileRead.Oversized ->
                    return Refinement.Rejected(
                        CallbackEffectPackFailure.Oversized(CallbackEffectDocumentSource.Manifest)
                    )
            }
        if (manifest.packs.values.isEmpty() || manifest.packs.values.size > MAX_CALLBACK_EFFECT_PATTERNS)
            return Refinement.Rejected(
                CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)
            )
        val paths =
            when (val expanded = expand(files, manifest)) {
                is Refinement.Refined -> expanded.value
                is Refinement.Rejected -> return expanded
            }
        val packs = mutableListOf<AdmittedCallbackEffectPack>()
        for (path in paths) {
            val pack =
                when (val admitted = readPack(files, path)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return admitted
                }
            val existing = packs.firstOrNull { it.id == pack.id }
            if (existing != null)
                return Refinement.Rejected(CallbackEffectPackFailure.DuplicatePackId(pack.id, existing.path, pack.path))
            packs += pack
        }
        return select(packs, selection)
    }

    /** Decodes and admits one pack document, as `kast packs check` and tests see it. */
    fun admitPack(
        path: CallbackEffectPackPath,
        bytes: ByteArray,
    ): Refinement<AdmittedCallbackEffectPack, CallbackEffectPackFailure> {
        val source = CallbackEffectDocumentSource.Pack(path)
        val document =
            when (val decoded = decode(bytes, source, CallbackEffectPackDocument.serializer())) {
                is Refinement.Refined -> decoded.value
                is Refinement.Rejected -> return decoded
            }
        if (!document.withinSchemaBounds())
            return Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
        val seen = mutableSetOf<CallbackEffectRuleIdDocument>()
        for (rule in document.callbacks.values) if (!seen.add(rule.id))
            return Refinement.Rejected(CallbackEffectPackFailure.DuplicateRuleId(document.pack.id, rule.id))
        return Refinement.Refined(AdmittedCallbackEffectPack(path, CallbackEffectPackDigest.of(bytes), document))
    }

    private fun expand(
        files: CallbackEffectPackFiles,
        manifest: CallbackEffectPackManifestDocument,
    ): Refinement<List<CallbackEffectPackPath>, CallbackEffectPackFailure> {
        val paths = sortedSetOf<CallbackEffectPackPath>()
        for (pattern in manifest.packs.values) {
            when (val matched = expandPattern(files, pattern)) {
                is Refinement.Refined -> paths += matched.value
                is Refinement.Rejected -> return matched
            }
            if (paths.size > MAX_CALLBACK_EFFECT_PACKS)
                return Refinement.Rejected(CallbackEffectPackFailure.TooManyPacks)
        }
        return Refinement.Refined(paths.toList())
    }

    /** One manifest pattern must name at least one pack file inside the workspace. */
    private fun expandPattern(
        files: CallbackEffectPackFiles,
        pattern: CallbackEffectPackPatternDocument,
    ): Refinement<List<CallbackEffectPackPath>, CallbackEffectPackFailure> {
        val glob =
            when (val parsed = CallbackEffectPackGlob.parse(pattern)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected ->
                    return Refinement.Rejected(
                        when (parsed.failure) {
                            CallbackEffectPatternFailure.OUTSIDE_WORKSPACE ->
                                CallbackEffectPackFailure.OutsideWorkspace(pattern)
                            CallbackEffectPatternFailure.INVALID -> CallbackEffectPackFailure.InvalidPattern(pattern)
                        }
                    )
            }
        return when (val expansion = files.expand(glob)) {
            is CallbackEffectGlobExpansion.Matched -> {
                val matched = expansion.paths.filter(glob::matches)
                if (matched.isEmpty()) Refinement.Rejected(CallbackEffectPackFailure.UnmatchedPattern(pattern))
                else Refinement.Refined(matched)
            }
            CallbackEffectGlobExpansion.OutsideWorkspace ->
                Refinement.Rejected(CallbackEffectPackFailure.OutsideWorkspace(pattern))
            CallbackEffectGlobExpansion.Unreadable ->
                Refinement.Rejected(CallbackEffectPackFailure.PatternUnreadable(pattern))
        }
    }

    private fun readPack(
        files: CallbackEffectPackFiles,
        path: CallbackEffectPackPath,
    ): Refinement<AdmittedCallbackEffectPack, CallbackEffectPackFailure> {
        val source = CallbackEffectDocumentSource.Pack(path)
        return when (val read = files.read(path)) {
            is CallbackEffectFileRead.Found -> admitPack(path, read.bytes)
            CallbackEffectFileRead.Missing,
            CallbackEffectFileRead.Unreadable -> Refinement.Rejected(CallbackEffectPackFailure.Unreadable(source))
            CallbackEffectFileRead.Oversized -> Refinement.Rejected(CallbackEffectPackFailure.Oversized(source))
        }
    }

    private fun select(
        packs: List<AdmittedCallbackEffectPack>,
        selection: CallbackEffectPackSelection,
    ): Refinement<AdmittedCallbackEffectPacks, CallbackEffectPackFailure> {
        val byId = packs.associateBy { it.id }
        val selected =
            when (selection) {
                CallbackEffectPackSelection.All -> packs
                is CallbackEffectPackSelection.Named ->
                    selection.ids.map { id ->
                        byId[id] ?: return Refinement.Rejected(CallbackEffectPackFailure.UnknownPackId(id))
                    }
            }
        return Refinement.Refined(AdmittedCallbackEffectPacks(selected.sortedBy { it.id.value }))
    }

    private fun <Document> decode(
        bytes: ByteArray,
        source: CallbackEffectDocumentSource,
        serializer: KSerializer<Document>,
    ): Refinement<Document, CallbackEffectPackFailure> {
        if (bytes.size > MAX_CALLBACK_EFFECT_DOCUMENT_BYTES)
            return Refinement.Rejected(CallbackEffectPackFailure.Oversized(source))
        val text =
            try {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                return Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
            }
        // The format is read first, so that a future format stays distinct from a malformed document.
        val format =
            try {
                probe.decodeFromString(CallbackEffectFormatProbe.serializer(), text).format
            } catch (_: SerializationException) {
                return Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
            } catch (_: IllegalArgumentException) {
                return Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
            }
        when (CallbackEffectFormatDocument.parse(format)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return Refinement.Rejected(CallbackEffectPackFailure.UnknownFormat(source))
        }
        return try {
            Refinement.Refined(strict.decodeFromString(serializer, text))
        } catch (_: SerializationException) {
            Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
        } catch (_: IllegalArgumentException) {
            Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
        }
    }
}

@Serializable private data class CallbackEffectFormatProbe(val format: Int)

/** The collection bounds the published schema states and the list type alone does not enforce. */
private fun CallbackEffectPackDocument.withinSchemaBounds(): Boolean =
    callbacks.values.isNotEmpty() &&
        callbacks.values.size <= MAX_CALLBACK_EFFECT_RULES &&
        callbacks.values.all { rule ->
            rule.callable.parameters.values.size <= MAX_CALLBACK_EFFECT_PARAMETERS &&
                when (val effect = rule.effect) {
                    is CallbackEffectDocument.InPlace -> true
                    is CallbackEffectDocument.InvokedBy ->
                        effect.member.parameters.values.size <= MAX_CALLBACK_EFFECT_PARAMETERS
                }
        }

private fun relativeSegments(raw: String): Refinement<List<String>, CallbackEffectPatternFailure> {
    if (raw.startsWith("/") || raw.startsWith("~") || WINDOWS_ROOT.containsMatchIn(raw))
        return Refinement.Rejected(CallbackEffectPatternFailure.OUTSIDE_WORKSPACE)
    if (raw.isEmpty() || raw.contains('\\') || raw.any { it.isISOControl() })
        return Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
    val segments = raw.split('/')
    if (segments.any { it == ".." }) return Refinement.Rejected(CallbackEffectPatternFailure.OUTSIDE_WORKSPACE)
    if (segments.any { it.isEmpty() || it == "." }) return Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
    return Refinement.Refined(segments)
}

private fun matchSegments(pattern: List<String>, path: List<String>): Boolean {
    if (pattern.isEmpty()) return path.isEmpty()
    val head = pattern.first()
    if (head == "**") return (0..path.size).any { skip -> matchSegments(pattern.drop(1), path.drop(skip)) }
    if (path.isEmpty() || !matchSegment(head, path.first())) return false
    return matchSegments(pattern.drop(1), path.drop(1))
}

private fun matchSegment(pattern: String, name: String): Boolean {
    if (pattern.isEmpty()) return name.isEmpty()
    return when (val head = pattern.first()) {
        '*' -> (0..name.length).any { skip -> matchSegment(pattern.drop(1), name.drop(skip)) }
        '?' -> name.isNotEmpty() && matchSegment(pattern.drop(1), name.drop(1))
        else -> name.isNotEmpty() && name.first() == head && matchSegment(pattern.drop(1), name.drop(1))
    }
}

private val GLOB_CHARACTERS = setOf('*', '?', '[', ']', '{', '}')
private val WINDOWS_ROOT = Regex("^[A-Za-z]:")
private const val SHA256_HEX_LENGTH = 64
