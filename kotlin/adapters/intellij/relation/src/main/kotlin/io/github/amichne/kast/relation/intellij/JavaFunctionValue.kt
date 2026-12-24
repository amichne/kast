package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethodReferenceExpression

/**
 * A Java lambda body and a Java method reference run when their function object is invoked, not where they are written.
 * No proof covers that invocation, so neither names the enclosing member as a caller. A member of an anonymous class
 * inside a lambda owns its own calls.
 */
internal fun PsiElement.isJavaFunctionValue(): Boolean = isJavaMethodReference() || isInJavaLambda()

private fun PsiElement.isInJavaLambda(): Boolean =
    generateSequence(this to this) { (element, _) -> element.parent?.let { it to element } }
        .firstOrNull { (element, part) ->
            element is PsiLambdaExpression || element is PsiMember && !element.isBuiltFrom(part)
        }
        ?.first is PsiLambdaExpression

/** The superclass and the arguments of a Java anonymous class belong to the `new` around it, not to its members. */
internal fun PsiMember.isBuiltFrom(part: PsiElement): Boolean =
    this is PsiAnonymousClass && (part === baseClassReference || part === argumentList)

/** The name of `Owner::method`, or the class of `Owner::new`. */
internal fun PsiElement.isJavaMethodReference(): Boolean =
    this is PsiMethodReferenceExpression ||
        (parent as? PsiMethodReferenceExpression)?.let { it.isConstructor && it.qualifier === this } == true
