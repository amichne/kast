package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiCapturedWildcardType
import com.intellij.psi.PsiCaseLabelElementList
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiImportStaticStatement
import com.intellij.psi.PsiIntersectionType
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSwitchBlock
import com.intellij.psi.PsiType
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil

/** What Java proves about the value or the class that supplies a name. */
internal sealed interface JavaReceiver {
    /** The scopes that can hold the name. Java takes the name from the nearest scope that has it. */
    data class Scopes(val nearestFirst: List<JavaNameScope>) : JavaReceiver

    /** The qualifier is a package, a primitive value or another item without members. */
    data object NoMembers : JavaReceiver

    data object Unproven : JavaReceiver
}

/** Classes among which Java looks for a name at the same time. Some of them can be [missing] from what Java reads. */
internal class JavaNameScope(private val classes: List<PsiClass>, private val missing: Boolean) {
    fun inherits(owner: PsiClass): Boolean = classes.any { InheritanceUtil.isInheritorOrSelf(it, owner, true) }

    /** False when a member that Java cannot read can supply the name. */
    fun isRead(): Boolean = !missing && classes.none(PsiClass::hasUnresolvedSupertype)
}

/** Whether a name that does not resolve can be [member]. A receiver that is proven must be able to hold it. */
internal fun PsiJavaCodeReferenceElement.canReach(member: PsiMember): Boolean =
    when (val receiver = receiver()) {
        JavaReceiver.Unproven -> true
        JavaReceiver.NoMembers -> false
        is JavaReceiver.Scopes -> {
            val owner = member.containingClass
            owner == null || receiver.nearestFirst.any { it.inherits(owner) || !it.isRead() }
        }
    }

/** Whether the nearest scope that can supply this name holds [member], and no class without source can supply it. */
internal fun PsiJavaCodeReferenceElement.certainlyReaches(member: PsiMember): Boolean =
    when (val receiver = receiver()) {
        JavaReceiver.Unproven,
        JavaReceiver.NoMembers -> false
        is JavaReceiver.Scopes -> {
            val owner = member.containingClass
            owner != null && receiver.nearestFirst.firstOrNull { it.inherits(owner) || !it.isRead() }?.isRead() == true
        }
    }

internal fun PsiJavaCodeReferenceElement.receiver(): JavaReceiver =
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
        named is PsiClass -> JavaReceiver.Scopes(listOf(JavaNameScope(listOf(named), missing = false)))
        named is PsiPackage -> JavaReceiver.NoMembers
        JavaExpressionProof().isUnproven(this) -> JavaReceiver.Unproven
        else -> type?.classTypes().orEmpty().map(PsiClassType::resolve).receiver()
    }
}

private fun List<PsiClass?>.receiver(): JavaReceiver =
    if (isEmpty()) JavaReceiver.NoMembers else JavaReceiver.Scopes(listOf(scope()))

private fun List<PsiClass?>.scope(): JavaNameScope = JavaNameScope(filterNotNull(), missing = null in this)

/** The class types that supply the members of a value. An element of `List<? extends Leaf>` has those of `Leaf`. */
private fun PsiType.classTypes(): List<PsiClassType> =
    when (this) {
        is PsiClassType -> listOf(this)
        is PsiArrayType -> componentType.classTypes()
        is PsiIntersectionType -> conjuncts.flatMap { it.classTypes() }
        is PsiCapturedWildcardType -> upperBound.classTypes()
        else -> emptyList()
    }

/** An unqualified name comes from a class around it, from a supertype of such a class, or from a static import. */
private fun PsiJavaCodeReferenceElement.unqualifiedReceiver(): JavaReceiver {
    val around =
        generateSequence(PsiTreeUtil.getParentOfType(this, PsiClass::class.java)) {
            PsiTreeUtil.getParentOfType(it, PsiClass::class.java)
        }
    val (onDemand, named) =
        (containingFile as? PsiJavaFile)?.importList?.importStaticStatements.orEmpty().partition { it.isOnDemand }
    val imports =
        listOf(named.filter { it.referenceName == referenceName }, onDemand).map { statements ->
            statements.map(PsiImportStaticStatement::resolveTargetClass).scope()
        }
    return JavaReceiver.Scopes(around.map { listOf(it).scope() }.toList() + imports)
}
