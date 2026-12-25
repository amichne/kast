package io.github.amichne.kast.symbol.intellij

import com.intellij.navigation.NavigationItem
import com.intellij.psi.PsiAnnotationMethod
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiEnumConstantInitializer
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiTypeParameter
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest

internal val JAVA_DECLARATION_KINDS =
    setOf(
        CompilerSymbolKind.CLASSLIKE,
        CompilerSymbolKind.CONSTRUCTOR,
        CompilerSymbolKind.ENUM_ENTRY,
        CompilerSymbolKind.FUNCTION,
        CompilerSymbolKind.PROPERTY,
    )

/** Starts at a reacquired leaf, as the Kotlin inventory does, and never reads the consumed prefix again. */
internal fun PsiElement.javaInventoryDeclaration(request: SymbolDiscoveryRequest): IntellijInventoryDeclaration {
    val start = textRange.startOffset
    val member =
        generateSequence(this) { it.parent }
            .takeWhile { it !is PsiFile }
            .filterIsInstance<PsiMember>()
            .takeWhile { it.textRange.startOffset == start }
            .firstOrNull { declaration ->
                declaration.inventoryFamilies().any { it in request.requestedDeclarationKinds() }
            }
    return when {
        member == null -> IntellijInventoryDeclaration.None
        (member as? PsiNamedElement)?.javaLocationKind() in request.requestedDeclarationKinds() ->
            IntellijInventoryDeclaration.Selected(member as NavigationItem)
        else -> IntellijInventoryDeclaration.Unselectable
    }
}

/**
 * The kinds in which Kotlin can use a Java member. A record component is one property, and it has its accessor. A
 * constant of an enum stands for the class that its body declares.
 */
internal fun PsiMember.inventoryFamilies(): Set<CompilerSymbolKind> =
    when (this) {
        is PsiTypeParameter,
        is PsiEnumConstantInitializer -> emptySet()
        is PsiEnumConstant -> setOf(CompilerSymbolKind.ENUM_ENTRY)
        is PsiClass -> setOf(CompilerSymbolKind.CLASSLIKE)
        is PsiRecordComponent -> setOf(CompilerSymbolKind.PROPERTY)
        is PsiAnnotationMethod -> setOf(CompilerSymbolKind.FUNCTION, CompilerSymbolKind.PROPERTY)
        is PsiMethod -> setOf(if (isConstructor) CompilerSymbolKind.CONSTRUCTOR else CompilerSymbolKind.FUNCTION)
        is PsiField -> setOf(CompilerSymbolKind.PROPERTY)
        else -> emptySet()
    }
