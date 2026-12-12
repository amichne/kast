@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** The callback effect packs a query applies. A request without this field applies none and reads no pack file. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryCallbackEffectPacksDocument {
    /** Every pack the workspace manifest declares. */
    @Serializable @SerialName("ALL") data object All : QueryCallbackEffectPacksDocument

    /** Only the named packs; each must be declared. */
    @Serializable
    @SerialName("NAMED")
    data class Named(val ids: CallbackEffectPackIdsDocument) : QueryCallbackEffectPacksDocument

    fun selection(): CallbackEffectPackSelection =
        when (this) {
            All -> CallbackEffectPackSelection.All
            is Named -> ids.selection
        }
}

/** One to [MAX_CALLBACK_EFFECT_PACKS] distinct pack ids; decoding refuses an empty or repeated list. */
@Serializable(with = CallbackEffectPackIdsSerializer::class)
class CallbackEffectPackIdsDocument private constructor(val selection: CallbackEffectPackSelection.Named) {
    override fun equals(other: Any?): Boolean = other is CallbackEffectPackIdsDocument && selection == other.selection

    override fun hashCode(): Int = selection.hashCode()

    companion object {
        fun parse(
            ids: List<CallbackEffectPackIdDocument>
        ): Refinement<CallbackEffectPackIdsDocument, CallbackEffectPrimitiveFailure> =
            when {
                ids.size > MAX_CALLBACK_EFFECT_PACKS -> Refinement.Rejected(CallbackEffectPrimitiveFailure.TOO_MANY)
                ids.distinct().size != ids.size -> Refinement.Rejected(CallbackEffectPrimitiveFailure.DUPLICATE)
                else ->
                    when (val named = CallbackEffectPackSelection.Named.of(ids)) {
                        is Refinement.Refined -> Refinement.Refined(CallbackEffectPackIdsDocument(named.value))
                        is Refinement.Rejected -> named
                    }
            }
    }
}

internal object CallbackEffectPackIdsSerializer : kotlinx.serialization.KSerializer<CallbackEffectPackIdsDocument> {
    private val delegate = kotlinx.serialization.builtins.ListSerializer(CallbackEffectPackIdDocument.serializer())
    override val descriptor =
        annotatedDescriptor(
            delegate.descriptor,
            ProtocolCollectionConstraint(
                minimumItems = 1,
                maximumItems = MAX_CALLBACK_EFFECT_PACKS,
                uniqueItems = true,
            ),
        )

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: CallbackEffectPackIdsDocument) =
        delegate.serialize(encoder, value.selection.ids)

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): CallbackEffectPackIdsDocument =
        when (val parsed = CallbackEffectPackIdsDocument.parse(delegate.deserialize(decoder))) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected ->
                throw kotlinx.serialization.SerializationException(
                    "Callback effect pack ids rejected ${parsed.failure}"
                )
        }
}

/** One pack an answer was computed under, and the rules that changed the answer. */
@Serializable
data class QueryAppliedCallbackEffectPackDocument(
    val id: CallbackEffectPackIdDocument,
    val version: CallbackEffectPackVersionDocument,
    val sha256: CallbackEffectPackDigest,
    @ProtocolCollectionConstraint(maximumItems = MAX_CALLBACK_EFFECT_RULES, uniqueItems = true)
    val rules: BoundedProtocolList<QueryAppliedCallbackEffectRuleDocument>,
) {
    companion object {
        fun from(pack: AdmittedCallbackEffectPack, rules: Set<QueryAppliedCallbackEffectRuleDocument>) =
            QueryAppliedCallbackEffectPackDocument(
                id = pack.id,
                version = pack.document.pack.version,
                sha256 = pack.digest,
                rules = BoundedProtocolList.create(rules.sortedWith(APPLIED_RULE_ORDER)).refinedOrDefect(),
            )
    }
}

/** A rule that changed the answer, with the declaration the compiler bound it to. */
@Serializable
data class QueryAppliedCallbackEffectRuleDocument(
    val id: CallbackEffectRuleIdDocument,
    val declaration: ProtocolText,
    val origin: QueryAppliedCallbackEffectOriginDocument,
)

/** Where the bound declaration lives; a library declaration names the artifact the compiler read it from. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryAppliedCallbackEffectOriginDocument {
    @Serializable @SerialName("WORKSPACE") data object Workspace : QueryAppliedCallbackEffectOriginDocument

    @Serializable
    @SerialName("LIBRARY")
    data class Library(val artifact: ProtocolText) : QueryAppliedCallbackEffectOriginDocument
}

internal val APPLIED_RULE_ORDER: Comparator<QueryAppliedCallbackEffectRuleDocument> =
    compareBy({ it.id.value }, { it.declaration.value })

/** A finite projection of every pack failure, naming the file, pattern, pack, or rule it concerns. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryCallbackEffectPackFailureDocument {
    @Serializable
    @SerialName("MANIFEST_MISSING")
    data class ManifestMissing(val manifest: ProtocolText) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("UNREADABLE")
    data class Unreadable(val path: ProtocolText) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("OVERSIZED")
    data class Oversized(val path: ProtocolText) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("TOO_MANY_RULES")
    data class TooManyRules(
        val path: ProtocolText,
        @Required @EncodeDefault val collection: RuleCollection = RuleCollection.CALLBACKS,
        @Required
        @EncodeDefault
        @ProtocolIntegerConstraint(
            minimum = MAX_CALLBACK_EFFECT_RULES.toLong(),
            maximum = MAX_CALLBACK_EFFECT_RULES.toLong(),
        )
        val maximum: Int = MAX_CALLBACK_EFFECT_RULES,
        @Required @EncodeDefault val hint: Hint = Hint.SPLIT_RULES,
    ) : QueryCallbackEffectPackFailureDocument {
        init {
            require(maximum == MAX_CALLBACK_EFFECT_RULES)
        }

        @Serializable
        enum class RuleCollection {
            @SerialName("callbacks") CALLBACKS
        }

        @Serializable
        enum class Hint {
            @SerialName("Split the rules across pack files with distinct pack IDs.") SPLIT_RULES
        }
    }

    @Serializable
    @SerialName("MALFORMED")
    data class Malformed(val path: ProtocolText) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("UNKNOWN_FORMAT")
    data class UnknownFormat(val path: ProtocolText) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("INVALID_PATTERN")
    data class InvalidPattern(val pattern: CallbackEffectPackPatternDocument) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("OUTSIDE_WORKSPACE")
    data class OutsideWorkspace(val pattern: CallbackEffectPackPatternDocument) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("UNMATCHED_PATTERN")
    data class UnmatchedPattern(val pattern: CallbackEffectPackPatternDocument) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("PATTERN_UNREADABLE")
    data class PatternUnreadable(val pattern: CallbackEffectPackPatternDocument) :
        QueryCallbackEffectPackFailureDocument

    @Serializable @SerialName("TOO_MANY_PACKS") data object TooManyPacks : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("DUPLICATE_PACK_ID")
    data class DuplicatePackId(
        val pack: CallbackEffectPackIdDocument,
        val first: ProtocolText,
        val second: ProtocolText,
    ) : QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("DUPLICATE_RULE_ID")
    data class DuplicateRuleId(val pack: CallbackEffectPackIdDocument, val rule: CallbackEffectRuleIdDocument) :
        QueryCallbackEffectPackFailureDocument

    @Serializable
    @SerialName("UNKNOWN_PACK_ID")
    data class UnknownPackId(val pack: CallbackEffectPackIdDocument) : QueryCallbackEffectPackFailureDocument

    /** No declaration matches the rule's owner, name and parameter types on the current read. */
    @Serializable
    @SerialName("RULE_UNRESOLVED")
    data class RuleUnresolved(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryCallbackEffectPackFailureDocument

    /** More than one declaration matches the rule. */
    @Serializable
    @SerialName("RULE_AMBIGUOUS")
    data class RuleAmbiguous(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryCallbackEffectPackFailureDocument

    /** The candidate limit prevented proving either a unique match or the absence of any match. */
    @Serializable
    @SerialName("RULE_CANDIDATE_LIMIT")
    data class RuleCandidateLimit(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryCallbackEffectPackFailureDocument

    /** The rule's parameter index is not a parameter of the bound declaration. */
    @Serializable
    @SerialName("RULE_PARAMETER_OUT_OF_RANGE")
    data class RuleParameterOutOfRange(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryCallbackEffectPackFailureDocument

    /** Two applied rules bind the same parameter of the same declaration. */
    @Serializable
    @SerialName("RULE_TARGET_DUPLICATE")
    data class RuleTargetDuplicate(
        val first: QueryCallbackEffectRuleReferenceDocument,
        val second: QueryCallbackEffectRuleReferenceDocument,
    ) : QueryCallbackEffectPackFailureDocument

    /** The compiler could not be read to bind rules; nothing was applied. */
    @Serializable
    @SerialName("RULE_BINDING_UNAVAILABLE")
    data object RuleBindingUnavailable : QueryCallbackEffectPackFailureDocument

    companion object {
        fun from(failure: CallbackEffectPackFailure): QueryCallbackEffectPackFailureDocument =
            when (failure) {
                CallbackEffectPackFailure.ManifestMissing -> ManifestMissing(text(CALLBACK_EFFECT_MANIFEST_FILE))
                is CallbackEffectPackFailure.Unreadable -> Unreadable(failure.source.file())
                is CallbackEffectPackFailure.Oversized -> Oversized(failure.source.file())
                is CallbackEffectPackFailure.TooManyRules -> TooManyRules(text(failure.path.value))
                is CallbackEffectPackFailure.MalformedDocument -> Malformed(failure.source.file())
                is CallbackEffectPackFailure.UnknownFormat -> UnknownFormat(failure.source.file())
                is CallbackEffectPackFailure.InvalidPattern -> InvalidPattern(failure.pattern)
                is CallbackEffectPackFailure.OutsideWorkspace -> OutsideWorkspace(failure.pattern)
                is CallbackEffectPackFailure.UnmatchedPattern -> UnmatchedPattern(failure.pattern)
                is CallbackEffectPackFailure.PatternUnreadable -> PatternUnreadable(failure.pattern)
                CallbackEffectPackFailure.TooManyPacks -> TooManyPacks
                is CallbackEffectPackFailure.DuplicatePackId ->
                    DuplicatePackId(failure.pack, text(failure.first.value), text(failure.second.value))
                is CallbackEffectPackFailure.DuplicateRuleId -> DuplicateRuleId(failure.pack, failure.rule)
                is CallbackEffectPackFailure.UnknownPackId -> UnknownPackId(failure.pack)
            }
    }
}

private fun CallbackEffectDocumentSource.file(): ProtocolText =
    when (this) {
        CallbackEffectDocumentSource.Manifest -> text(CALLBACK_EFFECT_MANIFEST_FILE)
        is CallbackEffectDocumentSource.Pack -> text(path.value)
    }

private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).refinedOrDefect()

/** Values already admitted by a stronger type; a rejection here is a programming defect, not an expected failure. */
internal fun <Value> Refinement<Value, *>.refinedOrDefect(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Admitted pack value was rejected: $failure")
    }
