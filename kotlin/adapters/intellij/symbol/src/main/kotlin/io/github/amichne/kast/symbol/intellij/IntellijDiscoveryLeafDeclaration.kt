package io.github.amichne.kast.symbol.intellij

import com.intellij.psi.PsiElement
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias

/** Starts at a reacquired leaf, never walks the previously consumed semantic prefix. */
internal fun PsiElement.discoveryDeclaration(request: SymbolDiscoveryRequest): KtNamedDeclaration? {
    var element: PsiElement? = this
    while (element != null && element !is KtFile) {
        val declaration = element as? KtNamedDeclaration
        if (declaration != null && declaration.textRange.startOffset == textRange.startOffset) {
            val kind = declaration.discoveryCompilerKind()
            if (kind != null && kind in request.requestedDeclarationKinds()) return declaration
        }
        element = element.parent
    }
    return null
}

/**
 * An object literal and an anonymous function are expressions without a name, so no declaration universe holds them.
 * The declarations inside them are discovered on their own.
 */
internal fun KtNamedDeclaration.discoveryCompilerKind(): CompilerSymbolKind? =
    when (this) {
        is KtEnumEntry -> CompilerSymbolKind.ENUM_ENTRY
        is KtObjectDeclaration -> if (isObjectLiteral()) null else CompilerSymbolKind.CLASSLIKE
        is KtClassOrObject -> CompilerSymbolKind.CLASSLIKE
        is KtConstructor<*> -> CompilerSymbolKind.CONSTRUCTOR
        is KtNamedFunction -> if (isAnonymousFunction()) null else CompilerSymbolKind.FUNCTION
        is KtProperty -> CompilerSymbolKind.PROPERTY
        is KtTypeAlias -> CompilerSymbolKind.TYPE_ALIAS
        is KtParameter -> if (hasValOrVar()) CompilerSymbolKind.PROPERTY else null
        else -> null
    }

/** A function in a file or a class body is a declaration. One without a name there is an error in the source. */
private fun KtNamedFunction.isAnonymousFunction(): Boolean =
    nameIdentifier == null && parent !is KtFile && parent !is KtClassBody
