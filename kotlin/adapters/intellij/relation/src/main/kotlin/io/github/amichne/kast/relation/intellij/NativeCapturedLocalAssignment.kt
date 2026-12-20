@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.DeclaredCallbackValueBinding
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueExecutionOwner
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueInvocation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList

/**
 * The inventory resolves the LHS before entering here. The shape proves straight-line execution in both bodies. The
 * same charged inventory also visits the RHS and rejects returns that could bypass the assignment.
 */
internal fun KaSession.nativeCapturedLocalAssignment(
    scope: NativeLocalWriteScope,
    assignment: KtBinaryExpression,
    rhs: KtExpression,
): Refinement<ValueCapturedAssignment, ValueFlowUnsupportedCause> {
    val local = scope.binding
    if (local !is KtProperty) return nestedMutation()
    val body = assignment.parent as? KtBlockExpression
    val literal = body?.parent as? KtFunctionLiteral
    if (literal == null) return nestedMutation()
    when (val admitted = scope.admitSoleStatement(body, assignment)) {
        is Refinement.Rejected -> return admitted
        is Refinement.Refined -> Unit
    }
    val call = literal.directScopeCall()
    if (call == null || call.parent !== scope.block) return nestedMutation()
    val binding =
        when (val selected = readDeclaredCallbackValueBinding(literal, scope.execution.enclosing, scope.context)) {
            is Refinement.Rejected -> return selected
            is Refinement.Refined -> selected.value
        }
    if (binding.body.range != sourceValueRange(literal) || binding.contract.occurrence.range != sourceValueRange(call))
        return nestedMutation()
    when (val allowed = scope.permit()) {
        is Refinement.Rejected -> return allowed
        is Refinement.Refined -> Unit
    }
    val producer =
        when (val result = capturedProducer(rhs, binding, scope.context)) {
            is Refinement.Rejected -> return result
            is Refinement.Refined -> result.value
        }
    return when (
        val write =
            ValueCapturedAssignment.fromCompiler(sourceValueRange(local), sourceValueRange(assignment), producer)
    ) {
        is Refinement.Refined -> write
        is Refinement.Rejected -> nestedMutation()
    }
}

/** Walk direct children under the same grant instead of materializing an unbounded statement list. */
private fun NativeLocalWriteScope.admitSoleStatement(
    body: KtBlockExpression,
    assignment: KtBinaryExpression,
): Refinement<Unit, ValueFlowUnsupportedCause> {
    var child = body.firstChild
    while (child != null) {
        when (val allowed = permit()) {
            is Refinement.Rejected -> return allowed
            is Refinement.Refined -> if (child is KtExpression && child !== assignment) return nestedMutation()
        }
        child = child.nextSibling
    }
    return Refinement.Refined(Unit)
}

/** A safe call, guarded expression, stored lambda or enclosing call supplies no direct statement proof. */
private fun KtFunctionLiteral.directScopeCall(): KtExpression? {
    val lambda = parent as? KtLambdaExpression
    val argument = lambda?.parent as? KtValueArgument
    if (argument == null || argument.getArgumentExpression() !== lambda) return null
    val invocation =
        when (val container = argument.parent) {
            is KtCallExpression -> container
            is KtValueArgumentList -> container.parent as? KtCallExpression
            else -> null
        }
    return when (val expression = invocation?.valueInvocationExpression()) {
        is KtCallExpression -> expression
        is KtDotQualifiedExpression -> expression
        else -> null
    }
}

private fun KaSession.capturedProducer(
    rhs: KtExpression,
    binding: DeclaredCallbackValueBinding,
    context: IntellijCallbackFlowContext,
): Refinement<ValueInvocation, ValueFlowUnsupportedCause> {
    val call =
        when (rhs) {
            is KtCallExpression -> rhs
            is KtDotQualifiedExpression -> rhs.selectorExpression as? KtCallExpression
            else -> null
        }
    if (call == null || call.valueInvocationExpression() !== rhs) return nestedMutation()
    val declaration =
        when (val result = resolveProducerDeclaration(rhs, call)) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> return Refinement.Rejected(ValueFlowUnsupportedCause.UNRESOLVED_REFERENCE)
        }
    val producer =
        when (
            val resolved =
                nativeValueCallableEndpoint(
                    declaration = declaration,
                    enclosing = binding.enclosing,
                    scope = context.scope,
                    projection = context.projection,
                )
        ) {
            is Refinement.Rejected -> return resolved
            is Refinement.Refined -> resolved.value
        }
    val invocation =
        ValueInvocation.fromCompiler(
            enclosing = binding.enclosing,
            range = sourceValueRange(rhs),
            callable = producer,
            executionOwner = ValueExecutionOwner.declaredCallback(binding),
        )
    return when (invocation) {
        is Refinement.Refined -> invocation
        is Refinement.Rejected -> nestedMutation()
    }
}

private fun nestedMutation() = Refinement.Rejected(ValueFlowUnsupportedCause.NESTED_EXECUTION)
