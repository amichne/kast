package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiForeachStatement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPattern
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiResourceExpression
import com.intellij.psi.PsiResourceListElement
import com.intellij.psi.PsiResourceVariable
import com.intellij.psi.PsiType
import com.intellij.psi.util.PsiUtil
import com.intellij.util.JavaPsiConstructorUtil

/**
 * A call that Java makes without the callee's name in the source, so no native reference holds it. The reference
 * occupies the text that causes the call, and a locator restores it from that text.
 */
internal sealed class JavaImplicitCallReference(site: PsiElement, range: TextRange) :
    PsiReferenceBase<PsiElement>(site, range, false) {

    /** `for (T item : items)` calls `iterator()` of the static type, and a resource closes with `close()`. */
    class Member(site: PsiElement, text: PsiElement, private val call: JavaMemberCall) :
        JavaImplicitCallReference(site, text.textRange.shiftLeft(site.textRange.startOffset)) {
        /** The classes of the value that the statement calls. Empty when its type does not resolve. */
        val receivingClasses: List<PsiClass>
            get() = call.receiver()?.memberClasses(element).orEmpty()

        /** A type parameter goes before its bounds, because it knows which of them overrides the method of another. */
        override fun resolve(): PsiElement? =
            (listOfNotNull(PsiUtil.resolveClassInType(call.receiver())) + receivingClasses).firstNotNullOfOrNull { type
                ->
                type.visibleSignatures.firstOrNull { it.name == call.name && it.parameterTypes.isEmpty() }?.method
            }
    }

    /** The pattern `int a` in `Point(int a, int b)` calls the accessor `x()` of `record Point(int x, int y)`. */
    class Component(private val pattern: PsiPattern) :
        JavaImplicitCallReference(pattern, TextRange(0, pattern.textLength)) {
        override fun resolve(): PsiElement? = pattern.matchedComponent()?.calledJavaMethod()
    }

    /**
     * `super(...)` and `this(...)` name no class, and Java adds a missing `super()`. The reference resolves to the
     * class, as the name in a `new` does; [construction] proves the constructor.
     */
    class Delegation(site: PsiElement, range: TextRange, private val call: JavaDelegation) :
        JavaImplicitCallReference(site, range) {
        override fun resolve(): PsiClass? = call.constructed

        val callsOwnClass: Boolean
            get() = call.callsOwnClass

        fun construction(): IntellijJavaConstruction = call.construction()
    }
}

/** The method without parameters that a statement calls on its value. The type is null when it does not resolve. */
internal class JavaMemberCall(val name: String, val receiver: () -> PsiType?)

/** How one Java constructor, or a class without one, runs another constructor of its class or superclass. */
internal sealed interface JavaDelegation {
    /** Null when the superclass does not resolve. */
    val constructed: PsiClass?

    /** True for `this(...)`, which stays in the class. */
    val callsOwnClass: Boolean

    fun construction(): IntellijJavaConstruction

    /** A written `this(...)` or `super(...)`. */
    class Written(private val call: PsiMethodCallExpression) : JavaDelegation {
        override val callsOwnClass: Boolean = JavaPsiConstructorUtil.isChainedConstructorCall(call)

        override val constructed: PsiClass?
            get() {
                val owner = generateSequence(call.parent) { it.parent }.firstNotNullOfOrNull { it as? PsiClass }
                return if (callsOwnClass) owner else owner?.superClass
            }

        override fun construction(): IntellijJavaConstruction {
            val resolution = call.resolveMethodGenerics()
            return when (val constructor = resolution.element) {
                is PsiMethod ->
                    if (!resolution.isValidResult || call.hasOpenConstructor(constructor.containingClass))
                        IntellijJavaConstruction.Unresolved
                    else called(constructor)
                else -> withoutConstructor(constructed)
            }
        }
    }

    /** The `super()` that Java adds selects the constructor without parameters, or else the only variable-arity one. */
    class Added(private val owner: PsiClass) : JavaDelegation {
        override val callsOwnClass = false

        override val constructed: PsiClass?
            get() = owner.superClass

        override fun construction(): IntellijJavaConstruction {
            val constructors = constructed?.constructors.orEmpty()
            val selected =
                constructors.singleOrNull { it.parameterList.isEmpty }
                    ?: constructors.singleOrNull { it.isVarArgs && it.parameterList.parametersCount == 1 }
            return selected?.let(::called) ?: withoutConstructor(constructed)
        }
    }
}

private fun called(constructor: PsiMethod): IntellijJavaConstruction =
    (constructor.navigationElement as? PsiNamedElement)?.let(IntellijJavaConstruction::Called)
        ?: IntellijJavaConstruction.Unresolved

private fun withoutConstructor(constructed: PsiClass?): IntellijJavaConstruction =
    if (constructed != null && constructed.constructors.isEmpty()) IntellijJavaConstruction.NotConstruction
    else IntellijJavaConstruction.Unresolved

/** The calls that this element causes. An array loop calls no method. */
internal fun PsiElement.javaImplicitCalls(): List<JavaImplicitCallReference> =
    when (this) {
        is PsiForeachStatement -> listOfNotNull(iteratorCall())
        is PsiResourceListElement -> listOf(closeCall())
        is PsiPattern -> if (readsComponent()) listOf(JavaImplicitCallReference.Component(this)) else emptyList()
        is PsiReferenceExpression,
        is PsiMethod,
        is PsiClass -> listOfNotNull(javaDelegation())
        else -> emptyList()
    }

private fun PsiForeachStatement.iteratorCall(): JavaImplicitCallReference? =
    iteratedValue
        ?.takeUnless { it.type is PsiArrayType }
        ?.let { JavaImplicitCallReference.Member(this, it, JavaMemberCall("iterator", it::getType)) }

private fun PsiResourceListElement.closeCall(): JavaImplicitCallReference {
    val text =
        when (this) {
            is PsiResourceVariable -> nameIdentifier ?: this
            is PsiResourceExpression -> expression
            else -> this
        }
    return JavaImplicitCallReference.Member(this, text, JavaMemberCall("close", ::getType))
}

/** The delegation that this keyword writes, or that Java adds to this constructor or class. */
internal fun PsiElement.javaDelegation(): JavaImplicitCallReference.Delegation? =
    when (this) {
        is PsiReferenceExpression ->
            (parent as? PsiMethodCallExpression)
                ?.takeIf { it.methodExpression === this && JavaPsiConstructorUtil.isConstructorCall(it) }
                ?.let {
                    JavaImplicitCallReference.Delegation(this, TextRange(0, textLength), JavaDelegation.Written(it))
                }
        is PsiMethod -> addedDelegation()
        is PsiClass ->
            if (this is PsiAnonymousClass || constructors.isNotEmpty()) null
            else nameIdentifier?.let { addedDelegation(this, it, this) }
        else -> null
    }

private fun PsiMethod.addedDelegation(): JavaImplicitCallReference.Delegation? {
    val owner = containingClass
    if (!isConstructor || owner == null || JavaPsiConstructorUtil.findThisOrSuperCallInConstructor(this) != null)
        return null
    return nameIdentifier?.let { addedDelegation(this, it, owner) }
}

private fun addedDelegation(site: PsiElement, name: PsiElement, owner: PsiClass) =
    JavaImplicitCallReference.Delegation(
        site,
        name.textRange.shiftLeft(site.textRange.startOffset),
        JavaDelegation.Added(owner),
    )

/** The delegations of a Java class, one for each constructor, or one for a class that writes none. */
internal fun PsiClass.javaDelegations(): List<JavaImplicitCallReference.Delegation> =
    if (constructors.isEmpty()) listOfNotNull(javaDelegation())
    else
        constructors.mapNotNull { constructor ->
            val written = JavaPsiConstructorUtil.findThisOrSuperCallInConstructor(constructor)
            (written?.methodExpression ?: constructor).javaDelegation()
        }
