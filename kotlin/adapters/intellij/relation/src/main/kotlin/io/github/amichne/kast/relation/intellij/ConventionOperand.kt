package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import io.github.amichne.kast.symbol.contract.JavaArgumentLimit
import io.github.amichne.kast.symbol.contract.isKotlinConvention
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression

/** The syntax that calls this declaration without its name, or null for a declaration that every use names. */
internal fun PsiNamedElement.conventionSyntax(): ConventionSiteSyntax? =
    when (this) {
        is KtNamedFunction -> name?.let(ConventionSiteSyntax::forFunction)
        is PsiMethod -> name.takeIf { isKotlinConvention(it, argumentLimit()) }?.let(ConventionSiteSyntax::forFunction)
        is PsiRecordComponent -> calledJavaMethod()?.conventionSyntax()
        is KtParameter -> takeIf { it.isDataComponent() }?.componentPosition()?.let(ConventionSiteSyntax::Destructuring)
        else -> null
    }

private fun PsiMethod.argumentLimit(): JavaArgumentLimit =
    if (isVarArgs) JavaArgumentLimit.None else JavaArgumentLimit.AtMost(parameterList.parametersCount)

/** The value whose type selects the function of a convention call, as `a` does in `a + b`, `a[i]` and `a(x)`. */
internal sealed interface ConventionOperand {
    data class Value(val expression: KtExpression) : ConventionOperand

    /** The callee of `f(x)`. A name that resolves to no function can stand for a value with an `invoke`. */
    data class Callee(val expression: KtExpression, val receiver: KtExpression?) : ConventionOperand

    /** A destructured parameter of a lambda or of a loop. */
    data class Parameter(val parameter: KtParameter) : ConventionOperand

    data object Unknown : ConventionOperand
}

internal fun PsiElement.conventionOperand(): ConventionOperand =
    when (this) {
        is KtOperationReferenceExpression ->
            when (val operation = parent) {
                is KtBinaryExpression ->
                    if (getReferencedNameElementType() in RIGHT_OPERAND_TOKENS) operation.right.asOperand()
                    else operation.left.asOperand()
                is KtUnaryExpression -> operation.baseExpression.asOperand()
                else -> ConventionOperand.Unknown
            }
        is KtArrayAccessExpression -> arrayExpression.asOperand()
        is KtForExpression -> loopRange.asOperand()
        is KtPropertyDelegate -> expression.asOperand()
        is KtCallExpression ->
            calleeExpression?.let { callee ->
                val access = (parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === this }
                ConventionOperand.Callee(callee, access?.receiverExpression)
            } ?: ConventionOperand.Unknown
        is KtDestructuringDeclarationEntry ->
            (parent as? KtDestructuringDeclaration)?.operand() ?: ConventionOperand.Unknown
        is KtWhenConditionWithExpression -> comparedWhen()?.subjectExpression.asOperand()
        else -> ConventionOperand.Unknown
    }

private fun KtExpression?.asOperand(): ConventionOperand =
    if (this == null) ConventionOperand.Unknown else ConventionOperand.Value(this)

private fun KtDestructuringDeclaration.operand(): ConventionOperand =
    when (val written = initializer) {
        null -> (parent as? KtParameter)?.let(ConventionOperand::Parameter) ?: ConventionOperand.Unknown
        else -> ConventionOperand.Value(written)
    }

/** Whether K2 has no type for the value that selects the function which this syntax calls. */
internal fun PsiElement.hasOpenConventionOperand(observation: IntellijReadObservation): Boolean {
    val site = this as? KtElement
    val operand = conventionOperand()
    return site != null && operand != ConventionOperand.Unknown && observation.observedAnalyze(site) { isOpen(operand) }
}

/** Whether a call expression calls `invoke` of a value, or K2 cannot tell which function it calls. */
internal fun PsiElement.canCallInvoke(observation: IntellijReadObservation): Boolean {
    val call = this as? KtElement
    if (call == null) return true
    return observation.observedAnalyze(call) {
        isOpen(conventionOperand()) ||
            conventionReferences().filterIsInstance<KtReference>().any { it.resolveToSymbols().isNotEmpty() }
    }
}

private fun KaSession.isOpen(operand: ConventionOperand): Boolean =
    when (operand) {
        ConventionOperand.Unknown -> false
        is ConventionOperand.Value -> receiverChainHasError(operand.expression)
        is ConventionOperand.Parameter -> operand.parameter.symbol.returnType is KaErrorType
        is ConventionOperand.Callee ->
            operand.receiver?.let { receiverChainHasError(it) } == true ||
                when (val callee = operand.expression) {
                    is KtSimpleNameExpression -> callee.mainReference.resolveToSymbols().isEmpty()
                    else -> receiverChainHasError(callee)
                }
    }

/** `a in b` calls `contains` of the right operand. */
private val RIGHT_OPERAND_TOKENS = setOf(KtTokens.IN_KEYWORD, KtTokens.NOT_IN)
