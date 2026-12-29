package io.github.amichne.kast.relation.intellij

import com.intellij.psi.LambdaUtil
import com.intellij.psi.PsiCall
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEllipsisType
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.JavaPsiRecordUtil
import com.intellij.psi.util.PsiTypesUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.psi.util.TypeConversionUtil
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.elements.KtLightField
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.asJava.toLightElements
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * The Java members through which Java source uses one declaration: the declaration itself, or the accessors, methods,
 * constructors and fields that Java sees for a Kotlin one. A class has none, because its name resolves on its own.
 */
internal fun PsiNamedElement.javaMembers(): List<PsiMember> =
    when (this) {
        is PsiMethod -> listOf(this)
        is PsiField -> listOf(this)
        is PsiRecordComponent -> listOfNotNull(calledJavaMethod(), JavaPsiRecordUtil.getFieldForComponent(this))
        // Java cannot name the private field that holds a Kotlin property.
        is KtDeclaration ->
            (toLightElements() + exposedFields())
                .ifEmpty(::inheritedByFacade)
                .filterIsInstance<PsiMember>()
                .distinct()
                .filter { member ->
                    member is PsiMethod || member is PsiField && !member.hasModifierProperty(PsiModifier.PRIVATE)
                }
        else -> emptyList()
    }

private fun KtDeclaration.inheritedByFacade(): List<PsiMethod> =
    if (this is KtCallableDeclaration && isInCompiledFacade()) partMethods() else emptyList()

/** The light elements of a constructor property leave out the field that `@JvmField` exposes. */
private fun KtDeclaration.exposedFields(): List<PsiField> =
    if (this !is KtParameter) emptyList()
    else
        containingClassOrObject?.toLightClass()?.fields.orEmpty().filter {
            (it as? KtLightField)?.kotlinOrigin === this
        }

/** The word that every Java use of this member contains. A constructor is used by the name of its class. */
internal val PsiMember.usedName: String?
    get() = if (this is PsiMethod && isConstructor) containingClass?.name else name

/**
 * Whether [site] can use one of these members although Java resolution does not prove it. That is so when the name does
 * not resolve, when an argument or a receiver without a proven type can change the member that Java selects, and when a
 * call fits no overload. A site whose receiver is proven and cannot hold the member is no candidate, even if its name
 * does not resolve.
 */
internal fun List<PsiMember>.leavesOpen(site: PsiElement): Boolean {
    val reference = site as? PsiJavaCodeReferenceElement
    if (reference == null) return false
    return any { it.leavesOpen(reference) }
}

private fun PsiMember.leavesOpen(site: PsiJavaCodeReferenceElement): Boolean =
    when (this) {
        is PsiMethod -> if (isConstructor) leavesConstructionOpen(site) else leavesCallOpen(site)
        is PsiField ->
            site.names(this) && !site.isCallee() && canBeSeenFrom(site) && site.resolve() == null && site.canReach(this)
        else -> false
    }

/** Only the file of a private field can hold the top-level class that sees it. */
private fun PsiField.canBeSeenFrom(site: PsiElement): Boolean =
    !hasModifierProperty(PsiModifier.PRIVATE) || containingFile == site.containingFile

private fun PsiMethod.leavesConstructionOpen(site: PsiJavaCodeReferenceElement): Boolean =
    when (site) {
        is PsiMethodReferenceExpression -> site.isConstructor && site.resolve() == null
        else -> site.javaConstruction() == IntellijJavaConstruction.Unresolved
    }

private fun PsiMethod.leavesCallOpen(site: PsiJavaCodeReferenceElement): Boolean =
    site.names(this) && (isOverloadThatFails(site) || isUndecidedOverload(site) || canWinAt(site))

/**
 * Whether Java selects another method at [site] only because it cannot read a class. That class can have this compiled
 * method. In a module that reads each library, no such class exists.
 */
private fun PsiMethod.canWinAt(site: PsiJavaCodeReferenceElement): Boolean {
    val owner = (site.resolve() as? PsiMethod)?.containingClass
    if (owner == null || !isCompiled() || owner.qualifiedName == containingClass?.qualifiedName) return false
    val call = site.parent as? PsiMethodCallExpression
    if (site !is PsiMethodReferenceExpression && (call == null || !takes(call.argumentList.expressionCount)))
        return false
    val receiver = site.receiver()
    return receiver is JavaReceiver.Scopes &&
        receiver.nearestFirst.firstOrNull { it.inherits(owner) || !it.isRead() }?.isRead() == false
}

/** Java sees a compiled Kotlin function as a light method. */
private fun PsiMethod.isCompiled(): Boolean {
    val origin = (this as? KtLightElement<*, *>)?.kotlinOrigin as? PsiNamedElement
    return (origin ?: this).isBinaryDeclaration()
}

/** Whether this method fits [site], and Java cannot prove that it selects this method or another one. */
private fun PsiMethod.isUndecidedOverload(site: PsiJavaCodeReferenceElement): Boolean {
    val call = site.parent as? PsiMethodCallExpression
    if (site !is PsiMethodReferenceExpression) {
        if (call == null || !site.isCallee() || !takes(call.argumentList.expressionCount)) return false
    }
    return when (val selected = site.resolve()) {
        null -> site.canReach(this) && call?.let(::acceptsProvenArguments) != false
        is PsiMethod ->
            call != null && isOverloadOf(selected) && call.hasOpenOverload(overloads()) ||
                site.receiver() == JavaReceiver.Unproven && overrides(selected)
        else -> false
    }
}

/**
 * Whether [site] is a call that Java rejects, and the author can mean this method. That is so when no overload fits the
 * arguments, and when this one fits and the one that Java selects does not. The receiver certainly holds this method,
 * because a call of a class that Java cannot read can compile.
 */
private fun PsiMethod.isOverloadThatFails(site: PsiJavaCodeReferenceElement): Boolean {
    val call = site.parent as? PsiMethodCallExpression
    if (call == null || !site.isCallee() || !site.certainlyReaches(this)) return false
    val selected = call.resolveMethodGenerics()
    if (selected.isValidResult || selected.element?.navigationElement == navigationElement) return false
    val candidates = overloads() + site.multiResolve(true).mapNotNull { it.element as? PsiMethod }
    val fitting = candidates.filter { it.fits(call) }.map { it.navigationElement }
    return fitting.isEmpty() || navigationElement in fitting && selected.element?.navigationElement !in fitting
}

/** Whether the argument count and the erased types fit. A type that Java cannot read excludes no overload. */
private fun PsiMethod.fits(call: PsiMethodCallExpression): Boolean {
    val arguments = call.argumentList.expressions
    return takes(arguments.size) &&
        arguments.indices.all { index ->
            JavaExpressionProof().isUnproven(arguments[index]) ||
                erasedTypesAt(index, arguments.size).any { it.takesValueOf(arguments[index]) }
        }
}

/** The last parameter of a vararg method takes each element, or one array in place of all elements. */
private fun PsiMethod.erasedTypesAt(index: Int, count: Int): List<PsiType> {
    val parameters = parameterList.parameters
    val declared = (parameters.getOrNull(index) ?: parameters.lastOrNull())?.type
    val taken =
        if (declared is PsiEllipsisType)
            listOf(declared.componentType, declared).take(if (count == parameters.size) 2 else 1)
        else listOfNotNull(declared)
    return taken.map(TypeConversionUtil::erasure)
}

private fun PsiType.takesValueOf(argument: PsiExpression): Boolean {
    if (isUnresolved()) return true
    if (argument is PsiLambdaExpression || argument is PsiMethodReferenceExpression)
        return LambdaUtil.isFunctionalType(this)
    val type = argument.type
    if (type == null || PsiUtil.resolveClassInType(type)?.hasUnresolvedSupertype() == true) return true
    return TypeConversionUtil.isAssignable(this, type)
}

private fun PsiJavaCodeReferenceElement.names(member: PsiMember): Boolean =
    this is PsiReferenceExpression && referenceName == member.name

private fun PsiJavaCodeReferenceElement.isCallee(): Boolean =
    (parent as? PsiMethodCallExpression)?.methodExpression === this

private fun PsiMethod.isOverloadOf(other: PsiMethod): Boolean {
    val owner = containingClass
    if (owner == null) return false
    val otherOwner = other.containingClass
    if (otherOwner == null) return false
    return InheritanceUtil.isInheritorOrSelf(owner, otherOwner, true) ||
        InheritanceUtil.isInheritorOrSelf(otherOwner, owner, true)
}

private fun PsiMethod.overrides(other: PsiMethod): Boolean =
    findSuperMethods().any {
        it.navigationElement == other.navigationElement
    }

private fun PsiMethod.overloads(): List<PsiMethod> =
    containingClass?.findMethodsByName(name, true)?.toList() ?: listOf(this)

/**
 * Whether more than one of [candidates] can take these arguments, and an argument without a proven type decides which.
 */
internal fun PsiCall.hasOpenOverload(candidates: List<PsiMethod>): Boolean {
    val arguments = argumentList?.expressions.orEmpty().toList()
    val open = arguments.indices.filter { JavaExpressionProof().isUnproven(arguments[it]) }
    if (open.isEmpty()) return false
    val proven = arguments.indices - open.toSet()
    val possible = candidates.filter { candidate ->
        candidate.takes(arguments.size) && proven.all { candidate.accepts(it, arguments[it]) }
    }
    return open.any { index -> possible.mapNotNull { it.parameterTypeAt(index)?.canonicalText }.distinct().size > 1 }
}

private fun PsiMethod.acceptsProvenArguments(call: PsiCall): Boolean {
    val arguments = call.argumentList?.expressions.orEmpty()
    return arguments.indices.all { JavaExpressionProof().isUnproven(arguments[it]) || accepts(it, arguments[it]) }
}

private fun PsiMethod.parameterTypeAt(index: Int) =
    parameterList.parameters.let { it.getOrNull(index) ?: it.lastOrNull() }?.type?.let(TypeConversionUtil::erasure)

/** A lambda and a type parameter exclude no overload, because only full inference decides them. */
private fun PsiMethod.accepts(index: Int, argument: PsiExpression): Boolean {
    if (argument is PsiLambdaExpression || argument is PsiMethodReferenceExpression) return true
    val parameters = parameterList.parameters
    val parameter = parameters.getOrNull(index) ?: parameters.lastOrNull()
    if (parameter == null) return false
    if (parameter.isVarArgs || PsiTypesUtil.mentionsTypeParameters(parameter.type) { _: PsiTypeParameter -> true })
        return true
    val type = argument.type
    if (type == null) return true
    return TypeConversionUtil.isAssignable(TypeConversionUtil.erasure(parameter.type), TypeConversionUtil.erasure(type))
}

/**
 * Whether an argument without a proven type decides the constructor that this `new`, `this(...)` or `super(...)` calls.
 */
internal fun PsiCall.hasOpenConstructor(constructed: PsiClass?): Boolean =
    constructed != null && hasOpenOverload(constructed.constructors.toList())
