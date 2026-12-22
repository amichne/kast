package io.github.amichne.kast.change.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

enum class LiveReplaceBodyCompilationFailure {
    AUTHORITY_MOVED,
    PROJECT_UNAVAILABLE,
    TARGET_UNAVAILABLE,
    TARGET_READ_ONLY,
    TARGET_NOT_FUNCTION,
    TARGET_INLINE,
    TARGET_WITHOUT_BODY,
    TARGET_EXPRESSION_BODY,
    TARGET_CONTRACT,
    BODY_REJECTED,
    PREIMAGE_CHANGED,
    COMPILER_UNAVAILABLE,
}

sealed interface LiveReplaceBodyCompilation {
    data class Compiled(val intent: InstalledReplaceBodyIntent, val content: WorkspaceSourceContentHash) :
        LiveReplaceBodyCompilation

    data class Rejected(val failure: LiveReplaceBodyCompilationFailure) : LiveReplaceBodyCompilation
}

/** A compiler bound to a single live read. Resolve authority and target before reporting invalid input. */
fun interface LiveReplaceBodyCompiler {
    suspend fun compile(
        selector: SymbolSelector,
        input: Refinement<ReplaceBodySourceText, ReplaceBodySourceFailure>,
    ): LiveReplaceBodyCompilation
}
