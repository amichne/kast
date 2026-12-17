package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The sets a query applies. Without a selection, a query reads no set file at all. */
sealed interface DeclaredEffectSetSelection {
    data object All : DeclaredEffectSetSelection

    class Named private constructor(val ids: List<DeclaredEffectSetIdDocument>) : DeclaredEffectSetSelection {
        override fun equals(other: Any?): Boolean = other is Named && ids == other.ids

        override fun hashCode(): Int = ids.hashCode()

        companion object {
            /** Sorted and distinct; an empty selection is not a selection. */
            fun of(ids: List<DeclaredEffectSetIdDocument>): Refinement<Named, CallbackEffectPrimitiveFailure> =
                if (ids.isEmpty()) Refinement.Rejected(CallbackEffectPrimitiveFailure.EMPTY)
                else Refinement.Refined(Named(ids.distinct().sortedBy { it.value }))
        }
    }
}

/** The SHA-256 of a set file's exact bytes. */
@JvmInline
@kotlinx.serialization.Serializable(with = DeclaredEffectSetDigestSerializer::class)
value class DeclaredEffectSetDigest private constructor(val value: String) {
    companion object {
        fun of(bytes: ByteArray): DeclaredEffectSetDigest =
            DeclaredEffectSetDigest(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))

        fun parse(raw: String): Refinement<DeclaredEffectSetDigest, CallbackEffectPrimitiveFailure> =
            if (raw.length == SHA256_HEX_LENGTH && raw.all { it in '0'..'9' || it in 'a'..'f' })
                Refinement.Refined(DeclaredEffectSetDigest(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.INVALID_IDENTIFIER)
    }
}

internal object DeclaredEffectSetDigestSerializer :
    RefiningStringSerializer<DeclaredEffectSetDigest>(
        "DeclaredEffectSetDigest",
        SHA256_HEX_LENGTH,
        SHA256_HEX_LENGTH,
        "^[0-9a-f]{64}$",
    ) {
    override fun raw(value: DeclaredEffectSetDigest): String = value.value

    override fun refine(raw: String): Refinement<DeclaredEffectSetDigest, *> = DeclaredEffectSetDigest.parse(raw)
}

/** One admitted set with the identity of the bytes it was decoded from. */
class AdmittedDeclaredEffectSet
internal constructor(
    val path: DeclaredEffectSetPath,
    val digest: DeclaredEffectSetDigest,
    val document: DeclaredEffectSetDocument,
) {
    val id: DeclaredEffectSetIdDocument
        get() = document.set.id
}

/** The selected sets, sorted by id, with unique set ids and unique rule ids within each set. */
class AdmittedDeclaredEffectSets internal constructor(val sets: List<AdmittedDeclaredEffectSet>)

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
    data class Matched(val paths: List<DeclaredEffectSetPath>) : CallbackEffectGlobExpansion

    /** A match resolved, through a link, to a file outside the workspace root. */
    data object OutsideWorkspace : CallbackEffectGlobExpansion

    data object Unreadable : CallbackEffectGlobExpansion
}

/** The only effects set ingress needs, all relative to one workspace root. */
interface DeclaredEffectSetFiles {
    fun manifest(): CallbackEffectFileRead

    fun expand(glob: DeclaredEffectSetGlob): CallbackEffectGlobExpansion

    fun read(path: DeclaredEffectSetPath): CallbackEffectFileRead
}

/** Loads the manifest, expands its globs in sorted order, admits each set, and applies the selection. */
object DeclaredEffectSetIngress {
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
     * A run needs every set it selects. The first rejected file, in path order, that can block the selection rejects
     * the run before the selection is applied; a rejected file that declares only an unselected set does not.
     */
    fun load(
        files: DeclaredEffectSetFiles,
        selection: DeclaredEffectSetSelection,
    ): Refinement<AdmittedDeclaredEffectSets, DeclaredEffectSetFailure> {
        val loads =
            when (val read = inventory(files)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        val sets = mutableListOf<AdmittedDeclaredEffectSet>()
        for (load in loads) when (load) {
            is DeclaredEffectSetLoad.Admitted -> sets += load.set
            is DeclaredEffectSetLoad.Rejected ->
                when (DeclaredEffectSetSelectionBlock.of(selection, load.failure.subject)) {
                    DeclaredEffectSetSelectionBlock.BLOCKS -> return Refinement.Rejected(load.failure)
                    DeclaredEffectSetSelectionBlock.SPARES -> Unit
                }
        }
        return select(sets, selection)
    }

    /**
     * Every set file the manifest declares, in path order, each with its own outcome, so `kast declared-effects check`
     * can list a malformed set beside the ones that load. A manifest failure rejects the whole inventory.
     */
    fun inventory(files: DeclaredEffectSetFiles): Refinement<List<DeclaredEffectSetLoad>, DeclaredEffectSetFailure> {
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
        val admitted = mutableListOf<AdmittedDeclaredEffectSet>()
        return Refinement.Refined(
            paths.map { path ->
                when (val read = readSet(files, path)) {
                    is Refinement.Rejected -> DeclaredEffectSetLoad.Rejected(path, read.failure)
                    is Refinement.Refined -> {
                        val set = read.value
                        when (val existing = admitted.firstOrNull { it.id == set.id }) {
                            null -> {
                                admitted += set
                                DeclaredEffectSetLoad.Admitted(set)
                            }
                            else ->
                                DeclaredEffectSetLoad.Rejected(
                                    path,
                                    DeclaredEffectSetFailure.DuplicateSetId(set.id, existing.path, set.path),
                                )
                        }
                    }
                }
            }
        )
    }

    /** The manifest names one to [MAX_CALLBACK_EFFECT_PATTERNS] patterns; anything else rejects every set. */
    private fun readManifest(
        files: DeclaredEffectSetFiles
    ): Refinement<DeclaredEffectSetManifestDocument, DeclaredEffectSetFailure> {
        val manifest =
            when (val read = files.manifest()) {
                is CallbackEffectFileRead.Found ->
                    when (
                        val decoded =
                            decode(
                                read.bytes,
                                CallbackEffectDocumentSource.Manifest,
                                DeclaredEffectSetManifestDocument.serializer(),
                            )
                    ) {
                        is Refinement.Refined -> decoded.value
                        is Refinement.Rejected -> return decoded
                    }
                CallbackEffectFileRead.Missing -> return Refinement.Rejected(DeclaredEffectSetFailure.ManifestMissing)
                CallbackEffectFileRead.Unreadable ->
                    return Refinement.Rejected(
                        DeclaredEffectSetFailure.Unreadable(CallbackEffectDocumentSource.Manifest)
                    )
                CallbackEffectFileRead.Oversized ->
                    return Refinement.Rejected(
                        DeclaredEffectSetFailure.Oversized(CallbackEffectDocumentSource.Manifest)
                    )
            }
        if (manifest.files.values.isEmpty() || manifest.files.values.size > MAX_CALLBACK_EFFECT_PATTERNS)
            return Refinement.Rejected(
                DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)
            )
        return Refinement.Refined(manifest)
    }

    /** Decodes and admits one set document, as `kast declared-effects check` and tests see it. */
    fun admitSet(
        path: DeclaredEffectSetPath,
        bytes: ByteArray,
    ): Refinement<AdmittedDeclaredEffectSet, DeclaredEffectSetFileFailure> {
        val source = CallbackEffectDocumentSource.EffectSet(path)
        val document =
            when (val decoded = decode(bytes, source, DeclaredEffectSetDocument.serializer())) {
                is Refinement.Refined -> decoded.value
                is Refinement.Rejected -> return decoded
            }
        if (document.rules.values.size > MAX_CALLBACK_EFFECT_RULES)
            return Refinement.Rejected(DeclaredEffectSetFailure.TooManyRules(path))
        if (!document.withinSchemaBounds())
            return Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(source))
        val seen = mutableSetOf<CallbackEffectRuleIdDocument>()
        for (rule in document.rules.values) if (!seen.add(rule.id))
            return Refinement.Rejected(DeclaredEffectSetFailure.DuplicateRuleId(document.set.id, rule.id))
        return Refinement.Refined(AdmittedDeclaredEffectSet(path, DeclaredEffectSetDigest.of(bytes), document))
    }

    private fun expand(
        files: DeclaredEffectSetFiles,
        manifest: DeclaredEffectSetManifestDocument,
    ): Refinement<List<DeclaredEffectSetPath>, DeclaredEffectSetFailure> {
        val paths = sortedSetOf<DeclaredEffectSetPath>()
        for (pattern in manifest.files.values) {
            when (val matched = expandPattern(files, pattern)) {
                is Refinement.Refined -> paths += matched.value
                is Refinement.Rejected -> return matched
            }
            if (paths.size > MAX_DECLARED_EFFECT_SETS)
                return Refinement.Rejected(DeclaredEffectSetFailure.TooManySets)
        }
        return Refinement.Refined(paths.toList())
    }

    /** One manifest pattern must name at least one set file inside the workspace. */
    private fun expandPattern(
        files: DeclaredEffectSetFiles,
        pattern: DeclaredEffectSetPatternDocument,
    ): Refinement<List<DeclaredEffectSetPath>, DeclaredEffectSetFailure> {
        val glob =
            when (val parsed = DeclaredEffectSetGlob.parse(pattern)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected ->
                    return Refinement.Rejected(
                        when (parsed.failure) {
                            CallbackEffectPatternFailure.OUTSIDE_WORKSPACE ->
                                DeclaredEffectSetFailure.OutsideWorkspace(pattern)
                            CallbackEffectPatternFailure.INVALID -> DeclaredEffectSetFailure.InvalidPattern(pattern)
                        }
                    )
            }
        return when (val expansion = files.expand(glob)) {
            is CallbackEffectGlobExpansion.Matched -> {
                val matched = expansion.paths.filter(glob::matches)
                if (matched.isEmpty()) Refinement.Rejected(DeclaredEffectSetFailure.UnmatchedPattern(pattern))
                else Refinement.Refined(matched)
            }
            CallbackEffectGlobExpansion.OutsideWorkspace ->
                Refinement.Rejected(DeclaredEffectSetFailure.OutsideWorkspace(pattern))
            CallbackEffectGlobExpansion.Unreadable ->
                Refinement.Rejected(DeclaredEffectSetFailure.PatternUnreadable(pattern))
        }
    }

    private fun readSet(
        files: DeclaredEffectSetFiles,
        path: DeclaredEffectSetPath,
    ): Refinement<AdmittedDeclaredEffectSet, DeclaredEffectSetFileFailure> {
        val source = CallbackEffectDocumentSource.EffectSet(path)
        return when (val read = files.read(path)) {
            is CallbackEffectFileRead.Found -> admitSet(path, read.bytes)
            CallbackEffectFileRead.Missing,
            CallbackEffectFileRead.Unreadable -> Refinement.Rejected(DeclaredEffectSetFailure.Unreadable(source))
            CallbackEffectFileRead.Oversized -> Refinement.Rejected(DeclaredEffectSetFailure.Oversized(source))
        }
    }

    private fun select(
        sets: List<AdmittedDeclaredEffectSet>,
        selection: DeclaredEffectSetSelection,
    ): Refinement<AdmittedDeclaredEffectSets, DeclaredEffectSetFailure> {
        val byId = sets.associateBy { it.id }
        val selected =
            when (selection) {
                DeclaredEffectSetSelection.All -> sets
                is DeclaredEffectSetSelection.Named ->
                    selection.ids.map { id ->
                        byId[id] ?: return Refinement.Rejected(DeclaredEffectSetFailure.UnknownSetId(id))
                    }
            }
        return Refinement.Refined(AdmittedDeclaredEffectSets(selected.sortedBy { it.id.value }))
    }

    private fun <Document> decode(
        bytes: ByteArray,
        source: CallbackEffectDocumentSource,
        serializer: KSerializer<Document>,
    ): Refinement<Document, DeclaredEffectSetFileFailure> {
        if (bytes.size > MAX_CALLBACK_EFFECT_DOCUMENT_BYTES)
            return Refinement.Rejected(DeclaredEffectSetFailure.Oversized(source))
        val text =
            try {
                Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                return Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(source))
            }
        // The format is read first, so that a future format stays distinct from a malformed document.
        val format =
            try {
                probe.decodeFromString(CallbackEffectFormatProbe.serializer(), text).format
            } catch (_: SerializationException) {
                return Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(source))
            } catch (_: IllegalArgumentException) {
                return Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(source))
            }
        when (CallbackEffectFormatDocument.parse(format)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return Refinement.Rejected(DeclaredEffectSetFailure.UnknownFormat(source))
        }
        return try {
            Refinement.Refined(strict.decodeFromString(serializer, text))
        } catch (_: SerializationException) {
            Refinement.Rejected(decodeFailure(source, text))
        } catch (_: IllegalArgumentException) {
            Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(source))
        }
    }

    /** The bounded serializer can reject rules before the schema check in [admitSet]. */
    private fun decodeFailure(source: CallbackEffectDocumentSource, text: String): DeclaredEffectSetFileFailure {
        val malformed = DeclaredEffectSetFailure.MalformedDocument(source)
        if (source !is CallbackEffectDocumentSource.EffectSet) return malformed
        val set =
            try {
                strict.decodeFromString(CallbackEffectRuleLimitProbe.serializer(), text)
            } catch (_: IllegalArgumentException) {
                return malformed
            }
        return if (set.rules.size > MAX_CALLBACK_EFFECT_RULES) DeclaredEffectSetFailure.TooManyRules(source.path)
        else malformed
    }
}

@Serializable private data class CallbackEffectFormatProbe(val format: Int)

/**
 * Diagnose only rejected, byte-bounded files. Relax just the rules list, keeping every rule and nested list strict.
 * This probe cannot admit a set, even when a repeated rules key hides the original rejected list.
 */
@Serializable
private data class CallbackEffectRuleLimitProbe(
    @SerialName("\$schema") val schema: CallbackEffectSchemaReferenceDocument? = null,
    val format: CallbackEffectFormatDocument,
    val set: DeclaredEffectSetIdentityDocument,
    val rules: List<CallbackEffectRuleDocument>,
)

/** The remaining collection bounds the published schema states and the list type alone does not enforce. */
private fun DeclaredEffectSetDocument.withinSchemaBounds(): Boolean =
    rules.values.isNotEmpty() &&
        rules.values.all { rule ->
            rule.callable.parameters.values.size <= MAX_CALLBACK_EFFECT_PARAMETERS &&
                when (val effect = rule.effect) {
                    is CallbackEffectDocument.InPlace -> true
                    is CallbackEffectDocument.InvokedBy ->
                        effect.member.parameters.values.size <= MAX_CALLBACK_EFFECT_PARAMETERS
                }
        }

private const val SHA256_HEX_LENGTH = 64
