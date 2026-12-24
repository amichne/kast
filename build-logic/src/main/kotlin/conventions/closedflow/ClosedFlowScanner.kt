package conventions.closedflow

import conventions.syntax.KotlinSyntax
import conventions.syntax.line
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType

internal class ClosedFlowScanner : AutoCloseable {
    sealed interface Scan {
        data class Accepted(val findings: List<OpenFlowFinding>) : Scan

        data class Rejected(val violation: ClosedFlowViolation.MalformedSource) : Scan
    }

    private val syntax = KotlinSyntax("kast-closed-flow")

    fun scan(path: String, content: String): Scan =
        when (val parse = syntax.parse(path, content)) {
            is KotlinSyntax.Parse.Malformed ->
                Scan.Rejected(ClosedFlowViolation.MalformedSource(path, parse.line))
            is KotlinSyntax.Parse.Parsed -> {
                val forms = OpenFlowVisitor().also(parse.file::accept).found
                Scan.Accepted(
                    forms.map { (element, form) -> OpenFlowFinding(path, line(content, element.textOffset), form) }
                )
            }
        }

    override fun close() = syntax.close()
}

private class OpenFlowVisitor : KtTreeVisitorVoid() {
    val found = mutableListOf<Pair<PsiElement, OpenFlow>>()

    override fun visitReturnExpression(expression: KtReturnExpression) {
        super.visitReturnExpression(expression)
        inspect(expression, expression.discardsReason())
    }

    override fun visitBreakExpression(expression: KtBreakExpression) = inspect(expression, discardsReason = false)

    override fun visitContinueExpression(expression: KtContinueExpression) = inspect(expression, discardsReason = false)

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        if (function.erasesOutcome()) found += function to OpenFlow.ERASES_OUTCOME
    }

    private fun inspect(jump: KtExpressionWithLabel, discardsReason: Boolean) {
        when (jump.position()) {
            JumpPosition.ESCAPES_CLOSURE -> found += jump to OpenFlow.ESCAPES_CLOSURE
            JumpPosition.NESTED_IN_EXPRESSION -> found += jump to OpenFlow.NESTED_IN_EXPRESSION
            JumpPosition.BINDING -> if (discardsReason) found += jump to OpenFlow.DISCARDS_REASON
            JumpPosition.STATEMENT -> Unit
        }
    }
}

/** `fun <T> Refinement<T, *>.valueOrNull(): T?` drops the failure before a caller can see it. */
private fun KtNamedFunction.erasesOutcome(): Boolean {
    val input = receiverTypeReference ?: valueParameters.singleOrNull()?.typeReference
    return input?.outcomeName() in OUTCOMES && typeReference?.typeElement is KtNullableType
}

private fun KtTypeReference.outcomeName(): String? = (typeElement as? KtUserType)?.referencedName

/** The owned types that name a failure. */
private val OUTCOMES = setOf("Refinement", "Validation")
