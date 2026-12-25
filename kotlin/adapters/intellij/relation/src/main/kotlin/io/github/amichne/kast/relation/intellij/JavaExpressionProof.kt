package io.github.amichne.kast.relation.intellij

import com.intellij.psi.LambdaUtil
import com.intellij.psi.PsiArrayAccessExpression
import com.intellij.psi.PsiCall
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiConditionalExpression
import com.intellij.psi.PsiDiamondType
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiForeachStatement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiParenthesizedExpression
import com.intellij.psi.PsiPolyadicExpression
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSwitchExpression
import com.intellij.psi.PsiType
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiTypesUtil
import com.intellij.psi.util.PsiUtil

/**
 * Finds the Java expressions whose type is not proven. A name that does not resolve, such as an accessor that an
 * annotation processor generates, leaves its own type open, and each type that Java infers from it: a `var`, the
 * parameter of a lambda, or the result of a generic call. Java then reports no type, or a wider type such as `Object`.
 *
 * One instance answers one question, because a lambda can depend on the call that contains it.
 */
internal class JavaExpressionProof {
    private val visited = hashSetOf<PsiExpression>()

    fun isUnproven(expression: PsiExpression): Boolean {
        if (!visited.add(expression) || expression.namesNoValue()) return false
        if (expression !is PsiLambdaExpression && expression !is PsiMethodReferenceExpression) {
            if (expression.type.isUnresolved()) return true
        }
        return when (expression) {
            is PsiParenthesizedExpression -> expression.expression?.let(::isUnproven) == true
            is PsiMethodCallExpression -> isInferredFromUnproven(expression)
            is PsiNewExpression -> expression.infersTypeArguments() && anyArgumentUnproven(expression)
            is PsiReferenceExpression -> (expression.resolve() as? PsiVariable)?.let(::isInferredFromUnproven) == true
            is PsiConditionalExpression ->
                listOfNotNull(expression.thenExpression, expression.elseExpression).any(::isUnproven)
            is PsiSwitchExpression -> PsiUtil.getSwitchResultExpressions(expression).any(::isUnproven)
            is PsiPolyadicExpression ->
                expression.type?.equalsToText(STRING) != true && expression.operands.any(::isUnproven)
            is PsiArrayAccessExpression -> isUnproven(expression.arrayExpression)
            is PsiLambdaExpression -> LambdaUtil.getReturnExpressions(expression).any(::isUnproven)
            is PsiMethodReferenceExpression -> expression.resolve() == null
            else -> false
        }
    }

    fun anyArgumentUnproven(call: PsiCall): Boolean = call.argumentList?.expressions.orEmpty().any(::isUnproven)

    /** Only a type that mentions a type parameter takes its value from the receiver or from an argument. */
    private fun isInferredFromUnproven(call: PsiMethodCallExpression): Boolean {
        val method = call.resolveMethod()
        if (method == null) return true
        val result = method.returnType
        if (result == null) return false
        return PsiTypesUtil.mentionsTypeParameters(result) { true } &&
            (call.methodExpression.qualifierExpression?.let(::isUnproven) == true || anyArgumentUnproven(call))
    }

    private fun isInferredFromUnproven(variable: PsiVariable): Boolean =
        when (val source = variable.inferenceSource()) {
            JavaInferenceSource.Written -> false
            is JavaInferenceSource.Value -> isUnproven(source.expression)
            is JavaInferenceSource.Lambda ->
                when (val call = source.call) {
                    is PsiMethodCallExpression ->
                        call.resolveMethod() == null ||
                            call.methodExpression.qualifierExpression?.let(::isUnproven) == true ||
                            anyArgumentUnproven(call)
                    else -> call.resolveMethod() == null || anyArgumentUnproven(call)
                }
        }
}

/** The `Arrays` of `Arrays.stream(items)` names a class or a package, so it has no type to prove. */
private fun PsiExpression.namesNoValue(): Boolean =
    when ((this as? PsiReferenceExpression)?.resolve()) {
        is PsiClass,
        is PsiPackage -> true
        else -> false
    }

/** `new Box<>(value)` takes its type arguments from its own arguments. */
private fun PsiNewExpression.infersTypeArguments(): Boolean =
    classReference?.parameterList?.typeParameterElements.orEmpty().any { it.type is PsiDiamondType }

/** Where Java takes the type of a variable from. */
private sealed interface JavaInferenceSource {
    /** The declaration writes the type. */
    data object Written : JavaInferenceSource

    /** A `var` takes the type of its value, or of the element of an iterated value. */
    data class Value(val expression: PsiExpression) : JavaInferenceSource

    /** A lambda parameter takes its type from the call that receives the lambda. */
    data class Lambda(val call: PsiCall) : JavaInferenceSource
}

private fun PsiVariable.inferenceSource(): JavaInferenceSource {
    val value =
        when (this) {
            is PsiLocalVariable -> initializer?.takeIf { typeElement.isInferredType }
            is PsiParameter ->
                (declarationScope as? PsiForeachStatement)?.iteratedValue?.takeIf {
                    typeElement?.isInferredType == true
                }
            else -> null
        }
    if (value != null) return JavaInferenceSource.Value(value)
    val lambda = (this as? PsiParameter)?.declarationScope as? PsiLambdaExpression
    if (lambda == null || lambda.hasFormalParameterTypes()) return JavaInferenceSource.Written
    val call = PsiTreeUtil.getParentOfType(lambda, PsiCall::class.java) ?: return JavaInferenceSource.Written
    return if (call.argumentList?.expressions.orEmpty().any { PsiTreeUtil.isAncestor(it, lambda, false) })
        JavaInferenceSource.Lambda(call)
    else JavaInferenceSource.Written
}

/** No type, or a class type whose class does not resolve. An array has the state of its elements. */
internal fun PsiType?.isUnresolved(): Boolean =
    when (val component = this?.deepComponentType) {
        null -> true
        is PsiClassType -> component.resolve() == null
        else -> false
    }

/** True when a declared supertype of this class, or of one of its supertypes, does not resolve. */
internal fun PsiClass.hasUnresolvedSupertype(): Boolean {
    val pending = ArrayDeque(listOf(this))
    val seen = hashSetOf<PsiClass>()
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (!seen.add(current)) continue
        val supertypes = current.superTypes.map { it.resolve() }
        if (null in supertypes) return true
        pending += supertypes.filterNotNull()
    }
    return false
}

/** Whether a call with [count] arguments can select this method. */
internal fun PsiMethod.takes(count: Int): Boolean {
    val parameters = parameterList.parametersCount
    return if (isVarArgs) count >= parameters - 1 else count == parameters
}

private const val STRING = "java.lang.String"
