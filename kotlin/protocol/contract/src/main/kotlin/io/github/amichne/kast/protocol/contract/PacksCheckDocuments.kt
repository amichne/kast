package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.CapabilityMarker
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * `packs.check` reads every pack the workspace manifest declares, binds each rule on the current read, and reads each
 * bound rule's parameter once with the compiler alone. It runs no query, so it applies no rule and changes no answer.
 */
@Serializable data object PacksCheckRequest : OperationRequest

/** Every declared pack in path order, each with its own load outcome. */
@Serializable
data class PacksCheckResult(
    @ProtocolCollectionConstraint(maximumItems = MAX_CALLBACK_EFFECT_PACKS)
    val packs: BoundedProtocolList<PacksCheckPackDocument>
) : OperationResult {
    companion object {
        /** The inventory holds at most [MAX_CALLBACK_EFFECT_PACKS] packs, so the list bound cannot be exceeded. */
        fun of(packs: List<PacksCheckPackDocument>): PacksCheckResult =
            PacksCheckResult(BoundedProtocolList.create(packs).refinedOrDefect())
    }
}

/** One declared pack file: admitted with each rule's binding, or rejected with the reason a run would reject it. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface PacksCheckPackDocument {
    val path: ProtocolText

    @Serializable
    @SerialName("ADMITTED")
    data class Admitted(
        override val path: ProtocolText,
        val id: CallbackEffectPackIdDocument,
        val version: CallbackEffectPackVersionDocument,
        val sha256: CallbackEffectPackDigest,
        @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_CALLBACK_EFFECT_RULES)
        val rules: BoundedProtocolList<PacksCheckRuleDocument>,
    ) : PacksCheckPackDocument

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(override val path: ProtocolText, val failure: QueryCallbackEffectPackFailureDocument) :
        PacksCheckPackDocument

    companion object {
        /** An admitted pack has one to [MAX_CALLBACK_EFFECT_RULES] rules, each listed once in pack order. */
        fun admitted(pack: AdmittedCallbackEffectPack, rules: List<PacksCheckRuleDocument>): PacksCheckPackDocument =
            Admitted(
                ProtocolText.parse(pack.path.value).refinedOrDefect(),
                pack.id,
                pack.document.pack.version,
                pack.digest,
                BoundedProtocolList.create(rules).refinedOrDefect(),
            )

        fun rejected(load: CallbackEffectPackLoad.Rejected): PacksCheckPackDocument =
            Rejected(
                ProtocolText.parse(load.path.value).refinedOrDefect(),
                QueryCallbackEffectPackFailureDocument.from(load.failure),
            )
    }
}

/** One rule of an admitted pack, in pack order. */
@Serializable
data class PacksCheckRuleDocument(val id: CallbackEffectRuleIdDocument, val binding: PacksCheckRuleBindingDocument)

/**
 * What a `--packs` query does with one rule, read once from the rule's own parameter with the compiler alone. Each call
 * site still reads its own call, so a query can differ at a site whose call the parameter read cannot see.
 */
@Serializable
@JsonClassDiscriminator("type")
sealed interface PacksCheckRuleBindingDocument {
    /** The compiler leaves the rule's question open, and the rule closes it: a `--packs` query applies it. */
    @Serializable
    @SerialName("BOUND")
    data class Bound(val origin: PacksCheckRuleOriginDocument) : PacksCheckRuleBindingDocument

    /** The compiler already proves the answer, so a query keeps the compiler's answer and the rule changes nothing. */
    @Serializable
    @SerialName("COMPILER_PROVEN")
    data class CompilerProven(val origin: PacksCheckRuleOriginDocument, val proof: PacksCheckRuleProofDocument) :
        PacksCheckRuleBindingDocument

    /** The compiler refutes the rule, so a query keeps the rule in its evidence and fails closed. */
    @Serializable
    @SerialName("CONTRADICTED")
    data class Contradicted(val origin: PacksCheckRuleOriginDocument) : PacksCheckRuleBindingDocument

    /** The rule cannot close what the compiler leaves open, so a query keeps the compiler's open answer. */
    @Serializable
    @SerialName("UNPROVEN")
    data class Unproven(val origin: PacksCheckRuleOriginDocument, val reason: PacksCheckRuleUnprovenDocument) :
        PacksCheckRuleBindingDocument

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(val failure: QueryCallbackEffectPackFailureDocument) : PacksCheckRuleBindingDocument
}

@Serializable
enum class PacksCheckRuleOriginDocument {
    WORKSPACE,
    LIBRARY,
}

/** The compiler evidence that already proves a rule's answer. */
@Serializable
enum class PacksCheckRuleProofDocument {
    /** A scan of the callable's body proves how the parameter runs. */
    SCAN,

    /** The callable's compiled `callsInPlace` contract proves how the parameter runs. */
    BINARY_CONTRACT,

    /** The parameter is inline, so the compiler runs its argument in place. */
    INLINE_PARAMETER,
}

/** Why a rule cannot close what the compiler leaves open. */
@Serializable
enum class PacksCheckRuleUnprovenDocument {
    /** The rule's parameter has no function type and no functional interface type, so no lambda can bind to it. */
    NOT_A_FUNCTION_PARAMETER,

    /** The compiler could not ground the rule's function, or the member an `INVOKED_BY` rule names. */
    TARGET_UNGROUNDED,

    /** Kast reads this library callable with its own reviewed model, and that model keeps precedence. */
    REVIEWED_MODEL,

    /** The compiler leaves a cause that the rule's effect does not close. */
    CAUSE_NOT_CLOSED,

    /** The read reached its work or time limit before it found the answer. */
    LIMIT_REACHED,
}

/** The listing is whole, but a `--packs` run would not apply at least one listed rule as the rule declares. */
@Serializable
enum class PacksCheckQualification : OperationQualification {
    /**
     * A pack or rule is rejected, contradicted, or unproven, so a `--packs` run rejects it or leaves its answer open.
     */
    PACKS_REJECTED,

    /** Every rule binds, but the compiler already proves at least one rule's answer, so that rule changes nothing. */
    RULES_COMPILER_PROVEN,
}

/** The packs could not be listed at all: the manifest failed to load, or the compiler could not be read. */
@Serializable data class PacksCheckRejection(val cause: QueryCallbackEffectPackFailureDocument) : OperationRejection

interface PacksCheckCapability : CapabilityMarker
