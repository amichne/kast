package conventions.closedflow

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtContainerNode
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtFinallySection
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/** Where a jump sits, relative to the function, lambda, or loop that it ends. */
internal enum class JumpPosition {
    /** The jump leaves at least one lambda that does not own it, so the lambda is not a closed value. */
    ESCAPES_CLOSURE,

    /** The jump sits inside a larger expression, so extracting that expression changes control flow. */
    NESTED_IN_EXPRESSION,

    /** The jump is one alternative of a local binding or an assignment: `val x = a ?: return b`. */
    BINDING,
    STATEMENT,
}

internal fun KtExpressionWithLabel.position(): JumpPosition {
    var position = JumpPosition.STATEMENT
    var child: PsiElement = this
    var owner: PsiElement? = parent
    while (owner is KtElement) {
        if (endsAt(owner)) return position
        if (owner is KtFunctionLiteral) return JumpPosition.ESCAPES_CLOSURE
        position =
            when {
                position == JumpPosition.NESTED_IN_EXPRESSION -> position
                owner.binds(child) -> JumpPosition.BINDING
                owner.passesControl(child) || sharesTarget(owner) -> position
                else -> JumpPosition.NESTED_IN_EXPRESSION
            }
        child = owner
        owner = owner.parent
    }
    return position
}

/** True when this jump transfers control to the end of [owner], or out of it for a loop. */
private fun KtExpressionWithLabel.endsAt(owner: KtElement): Boolean =
    when (owner) {
        is KtFunctionLiteral -> getLabelName()?.let { it == owner.label() } ?: false
        is KtNamedFunction,
        is KtPropertyAccessor,
        is KtSecondaryConstructor,
        is KtClassInitializer -> true
        is KtLoopExpression ->
            this !is KtReturnExpression &&
                (getLabelName() == null || getLabelName() == (owner.parent as? KtLabeledExpression)?.getLabelName())
        else -> false
    }

/** `return when { a -> return x; else -> y }`: both jumps give a value of the same function to the same caller. */
private fun KtExpressionWithLabel.sharesTarget(owner: KtElement): Boolean =
    this is KtReturnExpression && owner is KtReturnExpression && getLabelName() == owner.getLabelName()

private fun KtElement.binds(child: PsiElement): Boolean =
    when (this) {
        is KtProperty -> initializer === child
        is KtDestructuringDeclaration -> initializer === child
        is KtBinaryExpression -> right === child && operationToken == KtTokens.EQ
        else -> false
    }

/** True when a jump in [child] has the same meaning at the place of the whole expression. */
private fun KtElement.passesControl(child: PsiElement): Boolean =
    when (this) {
        is KtBlockExpression,
        is KtContainerNode,
        is KtWhenEntry,
        is KtParenthesizedExpression,
        is KtLabeledExpression,
        is KtAnnotatedExpression,
        is KtTryExpression,
        is KtCatchClause,
        is KtFinallySection,
        is KtLambdaExpression -> true
        is KtLoopExpression -> child === body?.parent
        is KtIfExpression -> child !== condition?.parent
        is KtWhenExpression -> child !== subjectExpression
        is KtBinaryExpression -> right === child && operationToken == KtTokens.ELVIS
        else -> false
    }

/** An explicit label replaces the implicit one, which is the name of the called function. */
private fun KtFunctionLiteral.label(): String? {
    val outer =
        generateSequence(parent.parent) { it.parent }
            .first { it is KtLabeledExpression || !(it is KtAnnotatedExpression || it is KtParenthesizedExpression) }
    if (outer is KtLabeledExpression) return outer.getLabelName()
    val call = generateSequence(outer) { it.parent }.first { it !is KtValueArgument && it !is KtValueArgumentList }
    return (call as? KtCallExpression)?.calleeExpression?.text
}

/** True when the returned value cannot say why it was returned. */
internal fun KtReturnExpression.discardsReason(): Boolean =
    when (val value: KtExpression? = returnedExpression) {
        null -> true
        is KtConstantExpression -> true
        is KtPrefixExpression -> value.baseExpression is KtConstantExpression
        is KtStringTemplateExpression -> value.entries.isEmpty()
        is KtNameReferenceExpression -> value.getReferencedName() == "Unit"
        is KtCallExpression ->
            value.valueArguments.isEmpty() &&
                value.calleeExpression?.text.orEmpty().let { it in EMPTY_FACTORIES || EMPTY_FACTORY.matches(it) }
        else -> false
    }

private val EMPTY_FACTORIES = setOf("listOf", "setOf", "mapOf", "sequenceOf", "arrayOf", "buildList")
private val EMPTY_FACTORY = Regex("empty[A-Z]\\w*")
