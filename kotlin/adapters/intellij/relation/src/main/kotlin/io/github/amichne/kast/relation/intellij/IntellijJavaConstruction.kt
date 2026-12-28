package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiReference

/** The constructor that a Java `new` calls, as Java call resolution reports it, or why none is proven. */
internal sealed interface IntellijJavaConstruction {
    data class Called(val constructor: PsiNamedElement) : IntellijJavaConstruction

    /** The reference constructs nothing, or the class declares no constructor to call. */
    data object NotConstruction : IntellijJavaConstruction

    /** The `new` does not resolve to one applicable constructor, as when its arguments no longer match. */
    data object Unresolved : IntellijJavaConstruction
}

internal fun PsiReference.javaConstruction(): IntellijJavaConstruction {
    if (this is JavaImplicitCallReference.Delegation) return construction()
    val name = element
    if (name is PsiEnumConstant) return name.construction()
    val call =
        when (val parent = name.parent) {
            is PsiNewExpression -> parent.takeIf { it.classReference === name }
            is PsiAnonymousClass -> (parent.parent as? PsiNewExpression)?.takeIf { parent.baseClassReference === name }
            else -> null
        }
    // `new Box[1]` creates an array, and it calls no constructor of its element class.
    if (call == null || call.isArrayCreation) return IntellijJavaConstruction.NotConstruction
    val resolution = call.resolveMethodGenerics()
    val constructor = resolution.element as? PsiMethod
    if (constructor == null) {
        val constructed = resolve() as? PsiClass
        return if (constructed != null && constructed.constructors.isEmpty()) IntellijJavaConstruction.NotConstruction
        else IntellijJavaConstruction.Unresolved
    }
    if (!resolution.isValidResult || call.hasOpenConstructor(constructor.containingClass))
        return IntellijJavaConstruction.Unresolved
    return constructor.called()
}

/** The construction that calls this constructor. */
internal fun PsiMethod.called(): IntellijJavaConstruction =
    when (val target = javaTarget()) {
        is IntellijNamedTarget.Declared -> IntellijJavaConstruction.Called(target.declaration)
        IntellijNamedTarget.WithoutDeclaration,
        IntellijNamedTarget.Unknown -> IntellijJavaConstruction.Unresolved
    }

/** `LOW(1)` calls a constructor of its enum, and the name of the constant is the only text of the call. */
private fun PsiEnumConstant.construction(): IntellijJavaConstruction {
    val resolution = resolveMethodGenerics()
    return when (val constructor = resolution.element) {
        is PsiMethod ->
            if (!resolution.isValidResult || hasOpenConstructor(containingClass)) IntellijJavaConstruction.Unresolved
            else constructor.called()
        else ->
            if (containingClass?.constructors.isNullOrEmpty()) IntellijJavaConstruction.NotConstruction
            else IntellijJavaConstruction.Unresolved
    }
}
