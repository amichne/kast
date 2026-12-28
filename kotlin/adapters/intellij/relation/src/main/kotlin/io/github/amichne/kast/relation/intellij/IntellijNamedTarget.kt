package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.psi.KtCallableDeclaration

/** What a name can mean, before its compiler identity decides whether that is the subject of a read. */
internal sealed interface IntellijNamedTarget {
    data class Declared(val declaration: PsiNamedElement) : IntellijNamedTarget

    /** The compiler makes the symbol itself, so the name means no declaration. */
    data object WithoutDeclaration : IntellijNamedTarget

    /** The name means a declaration that this read cannot name, so it can be the subject. */
    data object Unknown : IntellijNamedTarget

    companion object {
        fun of(declaration: PsiElement?): IntellijNamedTarget =
            when (declaration) {
                null -> WithoutDeclaration
                is PsiNamedElement -> Declared(declaration)
                else -> Unknown
            }
    }
}

/**
 * The declaration that Java means by this element. A light element stands for its Kotlin declaration.
 *
 * A compiled declaration stands for itself. The platform navigates from it to the attached source of its library, but
 * the compiler never gives that source to a use in the workspace, so the two would look like different declarations.
 */
internal fun PsiElement.javaTarget(): IntellijNamedTarget {
    val declared = (this as? KtLightElement<*, *>)?.kotlinOrigin ?: this
    return when {
        declared is KtCallableDeclaration && declared.isInCompiledFacade() -> declared.inFacade()
        declared is PsiNamedElement && declared.isBinaryDeclaration() -> IntellijNamedTarget.Declared(declared)
        else -> IntellijNamedTarget.of(navigationElement)
    }
}
