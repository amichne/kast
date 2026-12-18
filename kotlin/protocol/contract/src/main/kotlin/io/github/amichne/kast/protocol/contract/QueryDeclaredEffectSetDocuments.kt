@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** The declared effect sets a query applies. A request without this field applies none and reads no set file. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryDeclaredEffectSetsDocument {
    /** Every set the workspace manifest declares. */
    @Serializable @SerialName("ALL") data object All : QueryDeclaredEffectSetsDocument

    /** Only the named sets; each must be declared. */
    @Serializable
    @SerialName("NAMED")
    data class Named(val ids: DeclaredEffectSetIdsDocument) : QueryDeclaredEffectSetsDocument

    fun selection(): DeclaredEffectSetSelection =
        when (this) {
            All -> DeclaredEffectSetSelection.All
            is Named -> ids.selection
        }
}

/** One to [MAX_DECLARED_EFFECT_SETS] distinct set ids; decoding refuses an empty or repeated list. */
@Serializable(with = DeclaredEffectSetIdsSerializer::class)
class DeclaredEffectSetIdsDocument private constructor(val selection: DeclaredEffectSetSelection.Named) {
    override fun equals(other: Any?): Boolean = other is DeclaredEffectSetIdsDocument && selection == other.selection

    override fun hashCode(): Int = selection.hashCode()

    companion object {
        fun parse(
            ids: List<DeclaredEffectSetIdDocument>
        ): Refinement<DeclaredEffectSetIdsDocument, CallbackEffectPrimitiveFailure> =
            when {
                ids.size > MAX_DECLARED_EFFECT_SETS -> Refinement.Rejected(CallbackEffectPrimitiveFailure.TOO_MANY)
                ids.distinct().size != ids.size -> Refinement.Rejected(CallbackEffectPrimitiveFailure.DUPLICATE)
                else ->
                    when (val named = DeclaredEffectSetSelection.Named.of(ids)) {
                        is Refinement.Refined -> Refinement.Refined(DeclaredEffectSetIdsDocument(named.value))
                        is Refinement.Rejected -> named
                    }
            }
    }
}

internal object DeclaredEffectSetIdsSerializer : kotlinx.serialization.KSerializer<DeclaredEffectSetIdsDocument> {
    private val delegate = kotlinx.serialization.builtins.ListSerializer(DeclaredEffectSetIdDocument.serializer())
    override val descriptor =
        annotatedDescriptor(
            delegate.descriptor,
            ProtocolCollectionConstraint(
                minimumItems = 1,
                maximumItems = MAX_DECLARED_EFFECT_SETS,
                uniqueItems = true,
            ),
        )

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: DeclaredEffectSetIdsDocument) =
        delegate.serialize(encoder, value.selection.ids)

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): DeclaredEffectSetIdsDocument =
        when (val parsed = DeclaredEffectSetIdsDocument.parse(delegate.deserialize(decoder))) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected ->
                throw kotlinx.serialization.SerializationException("Declared effect set ids rejected ${parsed.failure}")
        }
}

/** One set an answer was computed under, and the rules that changed the answer. */
@Serializable
data class QueryAppliedDeclaredEffectSetDocument(
    val id: DeclaredEffectSetIdDocument,
    val version: DeclaredEffectSetVersionDocument,
    val sha256: DeclaredEffectSetDigest,
    @ProtocolCollectionConstraint(maximumItems = MAX_CALLBACK_EFFECT_RULES, uniqueItems = true)
    val rules: BoundedProtocolList<QueryAppliedCallbackEffectRuleDocument>,
) {
    companion object {
        fun from(set: AdmittedDeclaredEffectSet, rules: Set<QueryAppliedCallbackEffectRuleDocument>) =
            QueryAppliedDeclaredEffectSetDocument(
                id = set.id,
                version = set.document.set.version,
                sha256 = set.digest,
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

/** A finite projection of every set failure, naming the file, pattern, set, or rule it concerns. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryDeclaredEffectSetFailureDocument {
    @Serializable
    @SerialName("MANIFEST_MISSING")
    data class ManifestMissing(val manifest: ProtocolText) : QueryDeclaredEffectSetFailureDocument

    /** The workspace still holds the pre-1.0.0 manifest; [hint] names the migration. */
    @Serializable
    @SerialName("LEGACY_MANIFEST")
    data class LegacyManifest(
        val path: ProtocolText,
        val manifest: ProtocolText,
        @Required @EncodeDefault val hint: Hint = Hint.MIGRATE_MANIFEST,
    ) : QueryDeclaredEffectSetFailureDocument {
        @Serializable
        enum class Hint {
            @SerialName(
                "Move the patterns from kast-packs.json to kast-declared-effects.json under \"files\", " +
                    "set \"format\" to 2, and delete kast-packs.json."
            )
            MIGRATE_MANIFEST
        }
    }

    @Serializable
    @SerialName("UNREADABLE")
    data class Unreadable(val path: ProtocolText) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("OVERSIZED")
    data class Oversized(val path: ProtocolText) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("TOO_MANY_RULES")
    data class TooManyRules(
        val path: ProtocolText,
        @Required @EncodeDefault val collection: RuleCollection = RuleCollection.RULES,
        @Required
        @EncodeDefault
        @ProtocolIntegerConstraint(
            minimum = MAX_CALLBACK_EFFECT_RULES.toLong(),
            maximum = MAX_CALLBACK_EFFECT_RULES.toLong(),
        )
        val maximum: Int = MAX_CALLBACK_EFFECT_RULES,
        @Required @EncodeDefault val hint: Hint = Hint.SPLIT_RULES,
    ) : QueryDeclaredEffectSetFailureDocument {
        init {
            require(maximum == MAX_CALLBACK_EFFECT_RULES)
        }

        @Serializable
        enum class RuleCollection {
            @SerialName("rules") RULES
        }

        @Serializable
        enum class Hint {
            @SerialName("Split the rules across effect set files with distinct set IDs.") SPLIT_RULES
        }
    }

    @Serializable
    @SerialName("MALFORMED")
    data class Malformed(val path: ProtocolText) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("UNKNOWN_FORMAT")
    data class UnknownFormat(val path: ProtocolText) : QueryDeclaredEffectSetFailureDocument

    /** The file declares format 1, which Kast read before 1.0.0; [hint] names the migration for its kind. */
    @Serializable
    @SerialName("RETIRED_FORMAT")
    data class RetiredFormat(val path: ProtocolText, @Required val hint: Hint) : QueryDeclaredEffectSetFailureDocument {
        @Serializable
        enum class Hint {
            @SerialName("Set \"format\" to 2 and name the set files under \"files\", which replaces \"packs\".")
            MIGRATE_MANIFEST,
            @SerialName("Set \"format\" to 2 and list the rules under \"rules\", which replaces \"callbacks\".")
            MIGRATE_SET;

            companion object {
                fun of(source: CallbackEffectDocumentSource): Hint =
                    when (source) {
                        CallbackEffectDocumentSource.Manifest -> MIGRATE_MANIFEST
                        is CallbackEffectDocumentSource.EffectSet -> MIGRATE_SET
                    }
            }
        }
    }

    @Serializable
    @SerialName("INVALID_PATTERN")
    data class InvalidPattern(val pattern: DeclaredEffectSetPatternDocument) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("OUTSIDE_WORKSPACE")
    data class OutsideWorkspace(val pattern: DeclaredEffectSetPatternDocument) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("UNMATCHED_PATTERN")
    data class UnmatchedPattern(val pattern: DeclaredEffectSetPatternDocument) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("PATTERN_UNREADABLE")
    data class PatternUnreadable(val pattern: DeclaredEffectSetPatternDocument) : QueryDeclaredEffectSetFailureDocument

    @Serializable @SerialName("TOO_MANY_SETS") data object TooManySets : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("DUPLICATE_SET_ID")
    data class DuplicateSetId(
        val set: DeclaredEffectSetIdDocument,
        val first: ProtocolText,
        val second: ProtocolText,
    ) : QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("DUPLICATE_RULE_ID")
    data class DuplicateRuleId(val set: DeclaredEffectSetIdDocument, val rule: CallbackEffectRuleIdDocument) :
        QueryDeclaredEffectSetFailureDocument

    @Serializable
    @SerialName("UNKNOWN_SET_ID")
    data class UnknownSetId(val set: DeclaredEffectSetIdDocument) : QueryDeclaredEffectSetFailureDocument

    /** No declaration matches the rule's owner, name and parameter types on the current read. */
    @Serializable
    @SerialName("RULE_UNRESOLVED")
    data class RuleUnresolved(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryDeclaredEffectSetFailureDocument

    /** More than one declaration matches the rule. */
    @Serializable
    @SerialName("RULE_AMBIGUOUS")
    data class RuleAmbiguous(val rule: QueryCallbackEffectRuleReferenceDocument) : QueryDeclaredEffectSetFailureDocument

    /** The candidate limit prevented proving either a unique match or the absence of any match. */
    @Serializable
    @SerialName("RULE_CANDIDATE_LIMIT")
    data class RuleCandidateLimit(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryDeclaredEffectSetFailureDocument

    /** The rule's parameter index is not a parameter of the bound declaration. */
    @Serializable
    @SerialName("RULE_PARAMETER_OUT_OF_RANGE")
    data class RuleParameterOutOfRange(val rule: QueryCallbackEffectRuleReferenceDocument) :
        QueryDeclaredEffectSetFailureDocument

    /** Two applied rules bind the same parameter of the same declaration. */
    @Serializable
    @SerialName("RULE_TARGET_DUPLICATE")
    data class RuleTargetDuplicate(
        val first: QueryCallbackEffectRuleReferenceDocument,
        val second: QueryCallbackEffectRuleReferenceDocument,
    ) : QueryDeclaredEffectSetFailureDocument

    /** The compiler could not be read to bind rules; nothing was applied. */
    @Serializable
    @SerialName("RULE_BINDING_UNAVAILABLE")
    data object RuleBindingUnavailable : QueryDeclaredEffectSetFailureDocument

    companion object {
        fun from(failure: DeclaredEffectSetFailure): QueryDeclaredEffectSetFailureDocument =
            when (failure) {
                DeclaredEffectSetFailure.ManifestMissing -> ManifestMissing(text(CALLBACK_EFFECT_MANIFEST_FILE))
                DeclaredEffectSetFailure.LegacyManifest ->
                    LegacyManifest(text(LEGACY_CALLBACK_EFFECT_MANIFEST_FILE), text(CALLBACK_EFFECT_MANIFEST_FILE))
                is DeclaredEffectSetFailure.Unreadable -> Unreadable(failure.source.file())
                is DeclaredEffectSetFailure.Oversized -> Oversized(failure.source.file())
                is DeclaredEffectSetFailure.TooManyRules -> TooManyRules(text(failure.path.value))
                is DeclaredEffectSetFailure.MalformedDocument -> Malformed(failure.source.file())
                is DeclaredEffectSetFailure.UnknownFormat -> UnknownFormat(failure.source.file())
                is DeclaredEffectSetFailure.RetiredFormat ->
                    RetiredFormat(failure.source.file(), RetiredFormat.Hint.of(failure.source))
                is DeclaredEffectSetFailure.InvalidPattern -> InvalidPattern(failure.pattern)
                is DeclaredEffectSetFailure.OutsideWorkspace -> OutsideWorkspace(failure.pattern)
                is DeclaredEffectSetFailure.UnmatchedPattern -> UnmatchedPattern(failure.pattern)
                is DeclaredEffectSetFailure.PatternUnreadable -> PatternUnreadable(failure.pattern)
                DeclaredEffectSetFailure.TooManySets -> TooManySets
                is DeclaredEffectSetFailure.DuplicateSetId ->
                    DuplicateSetId(failure.set, text(failure.first.value), text(failure.second.value))
                is DeclaredEffectSetFailure.DuplicateRuleId -> DuplicateRuleId(failure.set, failure.rule)
                is DeclaredEffectSetFailure.UnknownSetId -> UnknownSetId(failure.set)
            }
    }
}

private fun CallbackEffectDocumentSource.file(): ProtocolText =
    when (this) {
        CallbackEffectDocumentSource.Manifest -> text(CALLBACK_EFFECT_MANIFEST_FILE)
        is CallbackEffectDocumentSource.EffectSet -> text(path.value)
    }

private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).refinedOrDefect()

/** Values already admitted by a stronger type; a rejection here is a programming defect, not an expected failure. */
internal fun <Value> Refinement<Value, *>.refinedOrDefect(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Admitted set value was rejected: $failure")
    }
