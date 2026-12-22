package io.github.amichne.kast.change.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

enum class LiveAddDeclarationCompilationFailure {
    AUTHORITY_MOVED,
    PROJECT_UNAVAILABLE,
    TARGET_UNAVAILABLE,
    TARGET_NOT_KOTLIN,
    TARGET_NOT_TOP_LEVEL,
    TARGET_WITHOUT_BODY,
    TARGET_READ_ONLY,
    DECLARATION_REJECTED,
    COMPILER_UNAVAILABLE,
}

sealed interface LiveAddDeclarationCompilation {
    data class Compiled(val intent: InstalledAddDeclarationIntent, val content: WorkspaceSourceContentHash) :
        LiveAddDeclarationCompilation

    data class Rejected(val failure: LiveAddDeclarationCompilationFailure) : LiveAddDeclarationCompilation
}

/** A compiler bound to a single live read. Resolve authority and target before reporting invalid input. */
fun interface LiveAddDeclarationCompiler {
    suspend fun compile(
        selector: SymbolSelector,
        input: Refinement<AddDeclarationSourceText, AddDeclarationSourceTextFailure>,
    ): LiveAddDeclarationCompilation
}
