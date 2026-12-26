package conventions.closedflow

import conventions.syntax.KotlinSyntax
import conventions.syntax.line
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTypeAlias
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
                    forms
                        .filter { (_, form) -> form.source == OpenFlowSource.ALL || isProductSource(path) }
                        .map { (element, form) -> OpenFlowFinding(path, line(content, element.textOffset), form) }
                )
            }
        }

    override fun close() = syntax.close()
}

/** Test source sets, test data and fixture projects are not part of the product. */
private fun isProductSource(path: String): Boolean = path.split('/').none(TEST_SEGMENT::matches)

private val TEST_SEGMENT = Regex("fixtures|testData|test|test[A-Z]\\w*|\\w+Test")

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

    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        if (property.isLocal && property.name == "_") found += property to OpenFlow.DROPS_OUTCOME
    }

    override fun visitBinaryWithTypeRHSExpression(expression: KtBinaryExpressionWithTypeRHS) {
        super.visitBinaryWithTypeRHSExpression(expression)
        if (expression.operationReference.getReferencedNameElementType() == KtTokens.AS_KEYWORD)
            found += expression.operationReference to OpenFlow.ASSUMES_TYPE
    }

    override fun visitAnnotationEntry(annotation: KtAnnotationEntry) {
        super.visitAnnotationEntry(annotation)
        if (annotation.hidesRules()) found += annotation to OpenFlow.HIDES_RULES
    }

    override fun visitImportDirective(directive: KtImportDirective) {
        super.visitImportDirective(directive)
        if (directive.alias != null && directive.importedFqName?.shortName()?.asString() in SUPPRESSIONS)
            found += directive to OpenFlow.HIDES_RULES
    }

    override fun visitTypeAlias(alias: KtTypeAlias) {
        super.visitTypeAlias(alias)
        if ((alias.getTypeReference()?.typeElement as? KtUserType)?.referencedName in SUPPRESSIONS)
            found += alias to OpenFlow.HIDES_RULES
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
