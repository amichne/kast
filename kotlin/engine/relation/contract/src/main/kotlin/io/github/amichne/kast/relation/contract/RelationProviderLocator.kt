package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

enum class RelationProviderElementClassFailure {
    BLANK
}

/** Exact native PSI implementation identity, detached only at the provider boundary. */
@JvmInline
value class RelationProviderElementClass private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<RelationProviderElementClass, RelationProviderElementClassFailure> =
            if (raw.isBlank()) Refinement.Rejected(RelationProviderElementClassFailure.BLANK)
            else Refinement.Refined(RelationProviderElementClass(raw))
    }
}

/** Detached native discovery evidence. */
sealed interface RelationProviderLocator {
    val file: SymbolDiscoveryFileIdentity
    val range: ExactDeclarationTextRange
    val descriptor: RelationProviderItemDescriptor

    val retainedBytes: Long
        get() = PROVIDER_LOCATOR_STRUCTURE_BYTES + detachedTextUnits() * PROVIDER_LOCATOR_UTF16_UNIT_BYTES

    data class Reference(
        override val file: SymbolDiscoveryFileIdentity,
        override val range: ExactDeclarationTextRange,
        override val descriptor: RelationProviderItemDescriptor,
    ) : RelationProviderLocator

    sealed interface Definition : RelationProviderLocator {
        val elementClass: RelationProviderElementClass
        val providerFile: SymbolDiscoveryFileIdentity

        data class Normalized(
            override val file: SymbolDiscoveryFileIdentity,
            override val range: ExactDeclarationTextRange,
            override val descriptor: RelationProviderItemDescriptor,
            override val elementClass: RelationProviderElementClass,
            override val providerFile: SymbolDiscoveryFileIdentity,
        ) : Definition

        data class Unsupported(
            override val file: SymbolDiscoveryFileIdentity,
            override val range: ExactDeclarationTextRange,
            override val descriptor: RelationProviderItemDescriptor,
            override val elementClass: RelationProviderElementClass,
            override val providerFile: SymbolDiscoveryFileIdentity,
        ) : Definition
    }

    sealed interface Callee : RelationProviderLocator {
        data class Reference(
            override val file: SymbolDiscoveryFileIdentity,
            override val range: ExactDeclarationTextRange,
            override val descriptor: RelationProviderItemDescriptor,
        ) : Callee

        data class CallbackSupplies(
            override val file: SymbolDiscoveryFileIdentity,
            override val range: ExactDeclarationTextRange,
            override val descriptor: RelationProviderItemDescriptor,
            val elementClass: RelationProviderElementClass,
        ) : Callee

        data class UnresolvedCall(
            override val file: SymbolDiscoveryFileIdentity,
            override val range: ExactDeclarationTextRange,
            override val descriptor: RelationProviderItemDescriptor,
            val elementClass: RelationProviderElementClass,
        ) : Callee
    }
}

internal fun RelationProviderLocator.canonicalIdentity(): String {
    val kind =
        when (this) {
            is RelationProviderLocator.Reference -> "reference"
            is RelationProviderLocator.Definition.Normalized ->
                "normalized-definition:${elementClass.value}:${providerFile.stableValue}"
            is RelationProviderLocator.Definition.Unsupported ->
                "unsupported-definition:${elementClass.value}:${providerFile.stableValue}"
            is RelationProviderLocator.Callee.Reference -> "callee-reference"
            is RelationProviderLocator.Callee.UnresolvedCall -> "unresolved-call:${elementClass.value}"
            is RelationProviderLocator.Callee.CallbackSupplies -> "callback-supplies:${elementClass.value}"
        }
    return "$kind:${file.stableValue}:${range.startInclusive}:${range.endExclusive}:${descriptor.value}"
}

internal fun RelationProviderLocator.detachedTextUnits(): Long =
    file.stableValue.length.toLong() +
        descriptor.value.length +
        when (this) {
            is RelationProviderLocator.Definition ->
                elementClass.value.length.toLong() + providerFile.stableValue.length
            is RelationProviderLocator.Callee.UnresolvedCall -> elementClass.value.length.toLong()
            is RelationProviderLocator.Callee.CallbackSupplies -> elementClass.value.length.toLong()
            is RelationProviderLocator.Reference,
            is RelationProviderLocator.Callee.Reference -> 0L
        }

// Quota estimate for the detached locator, range, two file identities, four String/backing-array headers,
// references, collection slot and alignment. Strings are charged independently even when storage is shared.
// This bounded field accounting is not a JVM heap measurement; JSON escaping belongs to projection budgets.
private const val PROVIDER_LOCATOR_STRUCTURE_BYTES = 512L
private const val PROVIDER_LOCATOR_UTF16_UNIT_BYTES = 2L
