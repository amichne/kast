package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.CapabilityMarker
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * `declared-effects.check` reads every set the workspace manifest declares, binds each rule on the current read, and
 * reads each bound rule's parameter once with the compiler alone. It runs no query, so it applies no rule and changes
 * no answer.
 */
@Serializable data object DeclaredEffectsCheckRequest : OperationRequest

/** Every declared set in path order, each with its own load outcome. */
@Serializable
data class DeclaredEffectsCheckResult(
    @ProtocolCollectionConstraint(maximumItems = MAX_DECLARED_EFFECT_SETS)
    val sets: BoundedProtocolList<DeclaredEffectsCheckSetDocument>
) : OperationResult {
    companion object {
        /** The inventory holds at most [MAX_DECLARED_EFFECT_SETS] sets, so the list bound cannot be exceeded. */
        fun of(sets: List<DeclaredEffectsCheckSetDocument>): DeclaredEffectsCheckResult =
            DeclaredEffectsCheckResult(BoundedProtocolList.create(sets).refinedOrDefect())
    }
}

/** One declared set file: admitted with each rule's binding, or rejected with the reason a run would reject it. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface DeclaredEffectsCheckSetDocument {
    val path: ProtocolText

    @Serializable
    @SerialName("ADMITTED")
    data class Admitted(
        override val path: ProtocolText,
        val id: DeclaredEffectSetIdDocument,
        val version: DeclaredEffectSetVersionDocument,
        val sha256: DeclaredEffectSetDigest,
        @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_CALLBACK_EFFECT_RULES)
        val rules: BoundedProtocolList<DeclaredEffectsCheckRuleDocument>,
    ) : DeclaredEffectsCheckSetDocument

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(override val path: ProtocolText, val failure: QueryDeclaredEffectSetFailureDocument) :
        DeclaredEffectsCheckSetDocument

    companion object {
        /** An admitted set has one to [MAX_CALLBACK_EFFECT_RULES] rules, each listed once in set order. */
        fun admitted(
            set: AdmittedDeclaredEffectSet,
            rules: List<DeclaredEffectsCheckRuleDocument>,
        ): DeclaredEffectsCheckSetDocument =
            Admitted(
                ProtocolText.parse(set.path.value).refinedOrDefect(),
                set.id,
                set.document.set.version,
                set.digest,
                BoundedProtocolList.create(rules).refinedOrDefect(),
            )

        fun rejected(load: DeclaredEffectSetLoad.Rejected): DeclaredEffectsCheckSetDocument =
            Rejected(
                ProtocolText.parse(load.path.value).refinedOrDefect(),
                QueryDeclaredEffectSetFailureDocument.from(load.failure),
            )
    }
}

/** One rule of an admitted set, in set order. */
@Serializable
data class DeclaredEffectsCheckRuleDocument(
    val id: CallbackEffectRuleIdDocument,
    val binding: DeclaredEffectsCheckRuleBindingDocument,
)

/**
 * What a `--declared-effects` query does with one rule, read once from the rule's own parameter with the compiler
 * alone. Each call site still reads its own call, so a query can differ at a site whose call the parameter read cannot
 * see.
 */
@Serializable
@JsonClassDiscriminator("type")
sealed interface DeclaredEffectsCheckRuleBindingDocument {
    /**
     * The compiler leaves the rule's question open, and the rule closes it: a `--declared-effects` query applies it.
     */
    @Serializable
    @SerialName("APPLIES")
    data class Applies(val origin: DeclaredEffectsCheckRuleOriginDocument) : DeclaredEffectsCheckRuleBindingDocument

    /**
     * Evidence without the rule already gives the answer, so a query keeps that answer and the rule changes nothing.
     * [proof] names the evidence. A `BINARY_CONTRACT` is a claim of the function's author that Kotlin does not verify.
     */
    @Serializable
    @SerialName("ALREADY_ANSWERED")
    data class AlreadyAnswered(
        val origin: DeclaredEffectsCheckRuleOriginDocument,
        val proof: InPlaceProofKind,
    ) : DeclaredEffectsCheckRuleBindingDocument

    /** The compiler refutes the rule, so a query keeps the rule in its evidence and fails closed. */
    @Serializable
    @SerialName("CONTRADICTED")
    data class Contradicted(val origin: DeclaredEffectsCheckRuleOriginDocument) :
        DeclaredEffectsCheckRuleBindingDocument

    /** The rule cannot close what the compiler leaves open, so a query keeps the compiler's open answer. */
    @Serializable
    @SerialName("NOT_APPLIED")
    data class NotApplied(
        val origin: DeclaredEffectsCheckRuleOriginDocument,
        val reason: DeclaredEffectsCheckRuleNotAppliedReasonDocument,
    ) : DeclaredEffectsCheckRuleBindingDocument

    /** The rule does not bind to exactly one declaration, so a query that selects its set rejects. */
    @Serializable
    @SerialName("INVALID")
    data class Invalid(val failure: QueryDeclaredEffectSetFailureDocument) : DeclaredEffectsCheckRuleBindingDocument
}

@Serializable
enum class DeclaredEffectsCheckRuleOriginDocument {
    WORKSPACE,
    LIBRARY,
}

/**
 * The evidence that proves how a callable runs its parameter in place. Every answer and `declared-effects check` spell
 * an in-place proof with these values, so a client matches one spelling per proof.
 */
@Serializable
enum class InPlaceProofKind {
    /** A scan of the callable's body proves how the parameter runs. */
    COMPILER_SCAN,

    /** The callable's compiled `callsInPlace` contract states how the parameter runs. Kotlin does not verify it. */
    BINARY_CONTRACT,

    /** The parameter is inline, so the compiler runs its argument in place. */
    INLINE_PARAMETER,

    /** A declared effect rule closes what the compiler leaves open. */
    DECLARED_EFFECT,
}

/** Why a rule cannot close what the compiler leaves open. */
@Serializable
enum class DeclaredEffectsCheckRuleNotAppliedReasonDocument {
    /** The rule's parameter has no function type and no functional interface type, so no lambda can bind to it. */
    NOT_A_FUNCTION_PARAMETER,

    /** The compiler could not ground the rule's function, or the member an `INVOKED_BY` rule names. */
    TARGET_UNGROUNDED,

    /** Kast reads this library callable with its own reviewed model, and that model keeps precedence. */
    REVIEWED_MODEL,

    /** The compiler leaves a cause that the rule's effect does not close. */
    CAUSE_NOT_CLOSED,

    /** The read reached its work limit before it found the answer. */
    WORK_LIMIT_REACHED,

    /** The read reached its time limit before it found the answer. */
    TIME_LIMIT_REACHED,

    /** The read reached its result limit before it found the answer. */
    RESULT_LIMIT_REACHED,

    /** The read reached its byte limit before it found the answer. */
    BYTE_LIMIT_REACHED,
}

/**
 * The listing is whole, but a `--declared-effects` run would not apply at least one listed rule as the rule declares.
 */
@Serializable
enum class DeclaredEffectsCheckQualification : OperationQualification {
    /**
     * A set is rejected, or a rule is invalid, contradicted or not applied, so a `--declared-effects` run rejects it or
     * leaves its answer open.
     */
    RULES_NOT_APPLIED,

    /** Every rule binds, but other evidence already gives at least one rule's answer, so that rule changes nothing. */
    RULES_ALREADY_ANSWERED,
}

/** The sets could not be listed at all: the manifest failed to load, or the compiler could not be read. */
@Serializable
data class DeclaredEffectsCheckRejection(val cause: QueryDeclaredEffectSetFailureDocument) : OperationRejection

interface DeclaredEffectsCheckCapability : CapabilityMarker
