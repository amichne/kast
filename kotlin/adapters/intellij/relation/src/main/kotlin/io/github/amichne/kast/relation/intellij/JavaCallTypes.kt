package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiCall
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFunctionalExpression
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiType
import com.intellij.psi.PsiWildcardType

/** What decides which overload a call in Java source is, without the overloads themselves. */
internal sealed interface JavaCallTypes {
    /** The body of a lambda or of a method reference also decides. */
    data object Open : JavaCallTypes

    /** The classes in the types of the arguments and of the receiver. */
    data class Known(val classes: Set<PsiClass>) : JavaCallTypes

    companion object {
        /** The call that [name] is in, or no class for a name that calls nothing. */
        fun of(name: PsiElement): JavaCallTypes {
            val call = name as? PsiCall ?: name.parent as? PsiCall
            val arguments = call?.argumentList?.expressions.orEmpty().toList()
            val receiver = (call as? PsiMethodCallExpression)?.methodExpression?.qualifierExpression
            return if (arguments.any { it is PsiFunctionalExpression }) Open
            else Known((arguments + listOfNotNull(receiver)).flatMapTo(linkedSetOf()) { it.type?.classes().orEmpty() })
        }

        private fun PsiType.classes(): List<PsiClass> =
            when (this) {
                is PsiArrayType -> componentType.classes()
                is PsiWildcardType -> bound?.classes().orEmpty()
                is PsiClassType -> listOfNotNull(resolve()) + parameters.flatMap { it.classes() }
                else -> emptyList()
            }
    }
}
