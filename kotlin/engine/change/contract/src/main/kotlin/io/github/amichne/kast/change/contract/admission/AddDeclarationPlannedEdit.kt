package io.github.amichne.kast.change.contract

import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

/** Closed planned edit families; KCS-015 permits exactly one declaration insertion. */
sealed interface AddDeclarationPlannedEdit {
    @ConsistentCopyVisibility
    data class InsertAfterDeclaration
    internal constructor(
        val file: SymbolDiscoveryFileIdentity.Workspace,
        val anchor: ExactDeclarationTextRange,
        val declaration: AddDeclarationSourceText,
    ) : AddDeclarationPlannedEdit

    @ConsistentCopyVisibility
    data class InsertIntoClassBody
    internal constructor(
        val file: SymbolDiscoveryFileIdentity.Workspace,
        val anchor: ExactDeclarationTextRange,
        val declaration: AddDeclarationSourceText,
    ) : AddDeclarationPlannedEdit
}
