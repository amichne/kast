package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.CapabilityMarker
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * `packs.check` reads every pack the workspace manifest declares and binds each rule on the current read. It runs no
 * query, so it applies no rule and changes no answer.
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

@Serializable
@JsonClassDiscriminator("type")
sealed interface PacksCheckRuleBindingDocument {
    /** The compiler bound the rule to exactly one Kotlin function, read from the workspace or a library. */
    @Serializable
    @SerialName("BOUND")
    data class Bound(val origin: PacksCheckRuleOriginDocument) : PacksCheckRuleBindingDocument

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(val failure: QueryCallbackEffectPackFailureDocument) : PacksCheckRuleBindingDocument
}

@Serializable
enum class PacksCheckRuleOriginDocument {
    WORKSPACE,
    LIBRARY,
}

/** The listing is whole, but a `--packs` run would reject at least one pack or rule it names. */
@Serializable
enum class PacksCheckQualification : OperationQualification {
    PACKS_REJECTED
}

/** The packs could not be listed at all: the manifest failed to load, or the compiler could not be read. */
@Serializable data class PacksCheckRejection(val cause: QueryCallbackEffectPackFailureDocument) : OperationRejection

interface PacksCheckCapability : CapabilityMarker
