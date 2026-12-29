package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot

/**
 * File-private declarations in different workspace files may share a compiler signature. A decompiled library
 * declaration and its attached source are two views of the same callable.
 */
internal sealed interface RuleDeclarationKey {
    val compiler: CompilerSymbolIdentity
    val origin: CallbackEffectRuleOrigin

    data class Workspace(
        override val compiler: CompilerSymbolIdentity,
        val file: SymbolDiscoveryFileIdentity.Workspace,
        val range: ExactDeclarationTextRange,
    ) : RuleDeclarationKey {
        override val origin = CallbackEffectRuleOrigin.WORKSPACE
    }

    data class Library(override val compiler: CompilerSymbolIdentity) : RuleDeclarationKey {
        override val origin = CallbackEffectRuleOrigin.LIBRARY
    }
}

internal fun ruleDeclarationKey(
    compiler: CompilerSymbolIdentity,
    declaration: PsiElement,
    workspaceRoot: CanonicalWorkspaceRoot,
): RuleDeclarationKey? {
    val file = declaration.containingFile?.virtualFile ?: return null
    val detached =
        when (val found = detachRelationFile(declaration.project, file, workspaceRoot)) {
            is IntellijDetachedRelationFile.Found -> found.identity
            IntellijDetachedRelationFile.Unsupported -> return null
        }
    return when (detached) {
        is SymbolDiscoveryFileIdentity.External -> RuleDeclarationKey.Library(compiler)
        is SymbolDiscoveryFileIdentity.Workspace -> {
            val range = declaration.textRange ?: return null
            when (val parsed = ExactDeclarationTextRange.parse(range.startOffset, range.endOffset)) {
                is Refinement.Refined -> RuleDeclarationKey.Workspace(compiler, detached, parsed.value)
                is Refinement.Rejected -> null
            }
        }
    }
}

internal fun CompilerGroundedSymbolEvidence.ruleDeclarationKey(): RuleDeclarationKey =
    when (val source = file) {
        is SymbolDiscoveryFileIdentity.External -> RuleDeclarationKey.Library(compilerIdentity)
        is SymbolDiscoveryFileIdentity.Workspace -> RuleDeclarationKey.Workspace(compilerIdentity, source, range)
    }
