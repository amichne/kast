package io.github.amichne.kast.symbol.contract

/** Detached public description projected from one exact selector. */
@ConsistentCopyVisibility
data class SymbolDescription
private constructor(
    val selector: SymbolSelector,
    val file: SymbolDiscoveryFileIdentity,
    val range: ExactDeclarationTextRange,
    /** UTF-16 offset of the source identifier, independent of the declaration start and selector identity. */
    val nameOffset: SymbolDiscoverySourceOffset?,
    val name: SymbolDiscoveryCandidateName,
    val qualifiedIdentity: ExactDeclarationQualifiedIdentity,
    val kind: CompilerSymbolKind,
    val signature: CanonicalCompilerSignature,
    val compilerIdentity: CompilerSymbolIdentity,
) {
    init {
        require(nameOffset == null || nameOffset.value in range.startInclusive until range.endExclusive)
    }

    companion object {
        /**
         * Proof transition: `SymbolSelector -> SymbolDescription`.
         *
         * Preserves the selector's root/generation authority and projects only detached compiler evidence. No PSI, VFS,
         * search scope, or compiler object crosses this contract boundary.
         */
        fun from(selector: SymbolSelector, nameOffset: SymbolDiscoverySourceOffset? = null): SymbolDescription =
            SymbolDescription(
                selector = selector,
                file = selector.file,
                range = selector.range,
                nameOffset = nameOffset,
                name = selector.name,
                qualifiedIdentity = selector.qualifiedIdentity,
                kind = selector.kind,
                signature = selector.signature,
                compilerIdentity = selector.compilerIdentity,
            )
    }
}
