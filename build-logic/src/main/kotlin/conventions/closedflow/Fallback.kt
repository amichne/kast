package conventions.closedflow

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtContainerNode
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * The value that code gives when no test succeeded, or null when each branch names its test.
 *
 * One plain test names both of its branches: `if (gaps.isEmpty()) Complete else Incomplete`. The last branch after two
 * or more tests has no name, and it also takes each case that nobody thought of. A failed type test and an absent value
 * have the same problem alone, because they do not say what the value was.
 */
internal fun KtExpression.fallback(): KtExpression? =
    when (this) {
        is KtBinaryExpression -> right?.takeIf { operationToken == KtTokens.ELVIS }
        is KtWhenExpression ->
            elseExpression?.takeIf { !testsOnlyNull() && (testCount() > 1 || testsKind() || followsTest()) }
        is KtIfExpression -> `else`?.takeIf { condition.testsKind() || followsTest() }
        else -> null
    }?.result()

/** The expression whose value leaves a branch. A decision inside the branch has branches of its own. */
private fun KtExpression.result(): KtExpression? {
    val steps =
        generateSequence(this) { step ->
            when (step) {
                is KtBlockExpression -> step.statements.lastOrNull()
                is KtParenthesizedExpression -> step.expression
                is KtReturnExpression -> step.returnedExpression
                else -> null
            }
        }
    return steps.last().takeUnless { it is KtIfExpression || it is KtWhenExpression || it is KtTryExpression }
}

private fun KtWhenExpression.testCount(): Int = entries.sumOf { it.conditions.size }

/** `when (x) { null -> A; else -> B }` is one plain test: the compiler knows that `x` is present in the last branch. */
private fun KtWhenExpression.testsOnlyNull(): Boolean =
    entries
        .flatMap { it.conditions.toList() }
        .all { (it as? KtWhenConditionWithExpression)?.expression?.text == "null" }

/** With a subject, each test compares or examines one value that can have more forms. */
private fun KtWhenExpression.testsKind(): Boolean =
    subjectExpression != null ||
        entries.any { entry -> entry.conditions.any { (it as? KtWhenConditionWithExpression)?.expression.testsKind() } }

/** `x is T` and `x != null`, alone or joined with other tests. */
private fun KtExpression?.testsKind(): Boolean =
    when (this) {
        is KtIsExpression -> !isNegated
        is KtParenthesizedExpression -> expression.testsKind()
        is KtBinaryExpression ->
            when (operationToken) {
                KtTokens.ANDAND,
                KtTokens.OROR -> left.testsKind() || right.testsKind()
                KtTokens.EXCLEQ -> left?.text == "null" || right?.text == "null"
                else -> false
            }
        else -> false
    }

/**
 * True for a test that only the fallback of another test reaches: `else if`, and a decision that ends such a branch.
 */
private fun PsiElement.followsTest(): Boolean =
    when (val owner = parent) {
        is KtContainerNode -> (owner.parent as? KtIfExpression)?.`else` === this
        is KtWhenEntry -> owner.isElse
        is KtBinaryExpression -> owner.operationToken == KtTokens.ELVIS && owner.right === this
        is KtBlockExpression -> owner.statements.lastOrNull() === this && owner.followsTest()
        is KtParenthesizedExpression,
        is KtReturnExpression -> owner.followsTest()
        else -> false
    }
