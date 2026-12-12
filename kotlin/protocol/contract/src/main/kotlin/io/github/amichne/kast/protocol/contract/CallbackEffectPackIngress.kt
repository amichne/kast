package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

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

    /**
     * A run needs every pack it selects. The first rejected file, in path order, that can block the selection rejects
     * the run before the selection is applied; a rejected file that declares only an unselected pack does not.
     */
    fun load(
        files: CallbackEffectPackFiles,
        selection: CallbackEffectPackSelection,
    ): Refinement<AdmittedCallbackEffectPacks, CallbackEffectPackFailure> {
        val loads =
            when (val read = inventory(files)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        val packs = mutableListOf<AdmittedCallbackEffectPack>()
        for (load in loads) when (load) {
            is CallbackEffectPackLoad.Admitted -> packs += load.pack
            is CallbackEffectPackLoad.Rejected ->
                when (CallbackEffectPackSelectionBlock.of(selection, load.failure.subject)) {
                    CallbackEffectPackSelectionBlock.BLOCKS -> return Refinement.Rejected(load.failure)
                    CallbackEffectPackSelectionBlock.SPARES -> Unit
                }
        }
        return select(packs, selection)
    }

    /**
     * Every pack file the manifest declares, in path order, each with its own outcome, so `kast packs check` can list a
     * malformed pack beside the ones that load. A manifest failure rejects the whole inventory.
     */
    fun inventory(files: CallbackEffectPackFiles): Refinement<List<CallbackEffectPackLoad>, CallbackEffectPackFailure> {
        val manifest =
            when (val read = readManifest(files)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        val paths =
            when (val expanded = expand(files, manifest)) {
                is Refinement.Refined -> expanded.value
                is Refinement.Rejected -> return expanded
            }
        val admitted = mutableListOf<AdmittedCallbackEffectPack>()
        return Refinement.Refined(
            paths.map { path ->
                when (val read = readPack(files, path)) {
                    is Refinement.Rejected -> CallbackEffectPackLoad.Rejected(path, read.failure)
                    is Refinement.Refined -> {
                        val pack = read.value
                        when (val existing = admitted.firstOrNull { it.id == pack.id }) {
                            null -> {
                                admitted += pack
                                CallbackEffectPackLoad.Admitted(pack)
                            }
                            else ->
                                CallbackEffectPackLoad.Rejected(
                                    path,
                                    CallbackEffectPackFailure.DuplicatePackId(pack.id, existing.path, pack.path),
                                )
                        }
                    }
                }
            }
        )
    }

    /** The manifest names one to [MAX_CALLBACK_EFFECT_PATTERNS] patterns; anything else rejects every pack. */
    private fun readManifest(
        files: CallbackEffectPackFiles
    ): Refinement<CallbackEffectPackManifestDocument, CallbackEffectPackFailure> {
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
        return Refinement.Refined(manifest)
    }

    /** Decodes and admits one pack document, as `kast packs check` and tests see it. */
    fun admitPack(
        path: CallbackEffectPackPath,
        bytes: ByteArray,
    ): Refinement<AdmittedCallbackEffectPack, CallbackEffectPackFileFailure> {
        val source = CallbackEffectDocumentSource.Pack(path)
        val document =
            when (val decoded = decode(bytes, source, CallbackEffectPackDocument.serializer())) {
                is Refinement.Refined -> decoded.value
                is Refinement.Rejected -> return decoded
            }
        if (document.callbacks.values.size > MAX_CALLBACK_EFFECT_RULES)
            return Refinement.Rejected(CallbackEffectPackFailure.TooManyRules(path))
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
    ): Refinement<AdmittedCallbackEffectPack, CallbackEffectPackFileFailure> {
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
    ): Refinement<Document, CallbackEffectPackFileFailure> {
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
            Refinement.Rejected(decodeFailure(source, text))
        } catch (_: IllegalArgumentException) {
            Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(source))
        }
    }

    /** The bounded serializer can reject callbacks before the schema check in [admitPack]. */
    private fun decodeFailure(source: CallbackEffectDocumentSource, text: String): CallbackEffectPackFileFailure {
        val malformed = CallbackEffectPackFailure.MalformedDocument(source)
        if (source !is CallbackEffectDocumentSource.Pack) return malformed
        val pack =
            try {
                strict.decodeFromString(CallbackEffectRuleLimitProbe.serializer(), text)
            } catch (_: IllegalArgumentException) {
                return malformed
            }
        return if (pack.callbacks.size > MAX_CALLBACK_EFFECT_RULES) CallbackEffectPackFailure.TooManyRules(source.path)
        else malformed
    }
}

@Serializable private data class CallbackEffectFormatProbe(val format: Int)

/**
 * Diagnose only rejected, byte-bounded files. Relax just the callbacks list, keeping every rule and nested list strict.
 * This probe cannot admit a pack, even when a repeated callbacks key hides the original rejected list.
 */
@Serializable
private data class CallbackEffectRuleLimitProbe(
    @SerialName("\$schema") val schema: CallbackEffectSchemaReferenceDocument? = null,
    val format: CallbackEffectFormatDocument,
    val pack: CallbackEffectPackIdentityDocument,
    val callbacks: List<CallbackEffectRuleDocument>,
)

/** The remaining collection bounds the published schema states and the list type alone does not enforce. */
private fun CallbackEffectPackDocument.withinSchemaBounds(): Boolean =
    callbacks.values.isNotEmpty() &&
        callbacks.values.all { rule ->
            rule.callable.parameters.values.size <= MAX_CALLBACK_EFFECT_PARAMETERS &&
                when (val effect = rule.effect) {
                    is CallbackEffectDocument.InPlace -> true
                    is CallbackEffectDocument.InvokedBy ->
                        effect.member.parameters.values.size <= MAX_CALLBACK_EFFECT_PARAMETERS
                }
        }

private const val SHA256_HEX_LENGTH = 64
