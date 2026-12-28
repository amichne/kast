package conventions.closedflow

import conventions.syntax.KotlinSyntax
import conventions.syntax.line
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtFile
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
        /** The [fallbacks] are not findings yet: [states] of other files decide what they claim. */
        data class Accepted(
            val findings: List<OpenFlowFinding>,
            val states: List<StateDeclaration>,
            val fallbacks: List<FallbackState>,
        ) : Scan

        data class Rejected(val violation: ClosedFlowViolation.MalformedSource) : Scan
    }

    private val syntax = KotlinSyntax("kast-closed-flow")

    fun scan(path: String, content: String): Scan =
        when (val parse = syntax.parse(path, content)) {
            is KotlinSyntax.Parse.Malformed ->
                Scan.Rejected(ClosedFlowViolation.MalformedSource(path, parse.line))
            is KotlinSyntax.Parse.Parsed -> {
                val visitor = OpenFlowVisitor(parse.file).also(parse.file::accept)
                // Product source cannot see the types of test source, which can have the same names.
                val canClaim = OpenFlow.CLAIMS_CERTAINTY.countsIn(path)
                val finding = { element: PsiElement, form: OpenFlow ->
                    OpenFlowFinding(path, line(content, element.textOffset), form)
                }
                Scan.Accepted(
                    findings =
                        visitor.found.filter { (_, form) -> form.countsIn(path) }.map { finding(it.first, it.second) },
                    states = visitor.states.filter { canClaim },
                    fallbacks =
                        visitor.fallbacks
                            .filter { canClaim }
                            .map { value ->
                                FallbackState(
                                    finding = finding(value, OpenFlow.CLAIMS_CERTAINTY),
                                    written = value.writtenStates(),
                                    scope = value.nameScope(parse.file),
                                )
                            },
                )
            }
        }

    override fun close() = syntax.close()
}

private fun OpenFlow.countsIn(path: String): Boolean = source == OpenFlowSource.ALL || isProductSource(path)

/** Test source sets, test data and fixture projects are not part of the product. */
private fun isProductSource(path: String): Boolean = path.split('/').none(TEST_SEGMENT::matches)

private val TEST_SEGMENT = Regex("fixtures|testData|test|test[A-Z]\\w*|\\w+Test")

private class OpenFlowVisitor(private val file: KtFile) : KtTreeVisitorVoid() {
    val found = mutableListOf<Pair<PsiElement, OpenFlow>>()
    val states = mutableListOf<StateDeclaration>()
    val fallbacks = mutableListOf<KtExpression>()

    override fun visitClassOrObject(declaration: KtClassOrObject) {
        super.visitClassOrObject(declaration)
        declaration.stateDeclaration(file)?.let(states::add)
    }

    override fun visitExpression(expression: KtExpression) {
        super.visitExpression(expression)
        expression.fallback()?.let(fallbacks::add)
    }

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
