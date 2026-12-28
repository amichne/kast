package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiCall
import com.intellij.psi.PsiCaseLabelElementList
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiImportStaticStatement
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSwitchBlock
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.JavaPsiRecordUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiTypesUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.psi.util.TypeConversionUtil
import org.jetbrains.kotlin.asJava.elements.KtLightField
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.asJava.toLightElements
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
            (toLightElements() + exposedFields()).filterIsInstance<PsiMember>().distinct().filter { member ->
                member is PsiMethod || member is PsiField && !member.hasModifierProperty(PsiModifier.PRIVATE)
            }
        else -> emptyList()
    }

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
    site.names(this) && (isOverloadThatFails(site) || isUndecidedOverload(site))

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
 * Whether [site] is a call that does not compile because it fits no overload, and Java selects another one or none. The
 * author can mean this one. An overload that Java selects in spite of the error is a use of that overload.
 */
private fun PsiMethod.isOverloadThatFails(site: PsiJavaCodeReferenceElement): Boolean {
    val call = site.parent as? PsiMethodCallExpression
    if (call == null || !site.isCallee()) return false
    if (overloads().any { it.fits(call) } || !site.canReach(this)) return false
    val selected = call.resolveMethodGenerics()
    return !selected.isValidResult &&
        selected.element?.navigationElement != navigationElement &&
        site.multiResolve(true).mapNotNull { it.element as? PsiMethod }.none { it.fits(call) }
}

private fun PsiMethod.fits(call: PsiMethodCallExpression): Boolean =
    takes(call.argumentList.expressionCount) && acceptsProvenArguments(call)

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

/** What Java proves about the value or the class that supplies a name. */
private sealed interface JavaReceiver {
    /** Classes that can hold the name: the class of the qualifier, or each class around an unqualified name. */
    data class Classes(val classes: List<PsiClass>) : JavaReceiver

    /** The qualifier is a package, a primitive value or another item without members. */
    data object NoMembers : JavaReceiver

    data object Unproven : JavaReceiver
}

/** A name that does not resolve can be [member] only through a receiver that can hold it. */
private fun PsiJavaCodeReferenceElement.canReach(member: PsiMember): Boolean =
    when (val receiver = receiver()) {
        JavaReceiver.Unproven -> true
        JavaReceiver.NoMembers -> false
        is JavaReceiver.Classes -> {
            val owner = member.containingClass
            owner == null ||
                receiver.classes.any {
                    InheritanceUtil.isInheritorOrSelf(it, owner, true) || it.hasUnresolvedSupertype()
                }
        }
    }

private fun PsiJavaCodeReferenceElement.receiver(): JavaReceiver =
    when (val source = (this as? PsiReferenceExpression)?.qualifierExpression ?: caseSelector()) {
        null -> if (qualifier == null) unqualifiedReceiver() else JavaReceiver.Unproven
        else -> source.receiver()
    }

/** An enum constant in a `case` label takes its class from the value of the `switch`. */
private fun PsiJavaCodeReferenceElement.caseSelector(): PsiExpression? =
    if (parent is PsiCaseLabelElementList) PsiTreeUtil.getParentOfType(this, PsiSwitchBlock::class.java)?.expression
    else null

private fun PsiExpression.receiver(): JavaReceiver {
    val named = (this as? PsiReferenceExpression)?.resolve()
    return when {
        named is PsiClass -> JavaReceiver.Classes(listOf(named))
        named is PsiPackage -> JavaReceiver.NoMembers
        JavaExpressionProof().isUnproven(this) -> JavaReceiver.Unproven
        else -> PsiUtil.resolveClassInType(type)?.let { JavaReceiver.Classes(listOf(it)) } ?: JavaReceiver.NoMembers
    }
}

/** An unqualified name comes from a class around it, from a supertype of such a class, or from a static import. */
private fun PsiElement.unqualifiedReceiver(): JavaReceiver {
    val imports =
        (containingFile as? PsiJavaFile)
            ?.importList
            ?.importStaticStatements
            .orEmpty()
            .map(PsiImportStaticStatement::resolveTargetClass)
    if (imports.any { it == null }) return JavaReceiver.Unproven
    val around =
        generateSequence(PsiTreeUtil.getParentOfType(this, PsiClass::class.java)) {
            PsiTreeUtil.getParentOfType(it, PsiClass::class.java)
        }
    return JavaReceiver.Classes(around.toList() + imports.filterNotNull())
}

/**
 * Whether an argument without a proven type decides the constructor that this `new`, `this(...)` or `super(...)` calls.
 */
internal fun PsiCall.hasOpenConstructor(constructed: PsiClass?): Boolean =
    constructed != null && hasOpenOverload(constructed.constructors.toList())
