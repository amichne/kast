@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.ValueFlowRejection
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueTransferEvidence
import io.github.amichne.kast.relation.contract.ValueTransferKind
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtContainerNode
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/** Expression destinations preserve the admitted value, owner, and matched call stack. */
internal class NativeValueExpressionFlow(
    private val request: ValueFlowRequest,
    private val owner: PsiElement,
    private val scope: CompiledRelationScope,
    private val projection: IntellijK2RelationProjection,
    private val allowance: IntellijRelationAllowance,
    private val retained: NativeValueFlowTransfers,
    private val permit: () -> Refinement<Unit, ValueFlowUnsupportedCause>,
) {
    private val observation = projection.observation
    private val arithmetic = NativeIntArithmetic(request.source, observation, retained)
    private val arguments =
        NativeValueArgumentFlow(
            request = request,
            scope = scope,
            projection = projection,
            retained = retained,
            allowance = allowance,
            arithmetic = arithmetic,
        )
    private var argumentRead: Refinement<Unit, ValueFlowRejection> = Refinement.Refined(Unit)
    private val typeOperations =
        NativeValueTypeOperations(
            source = request.source,
            observation = observation,
            allowance = request.budget.resources.workAllowance,
            retained = retained,
        )

    fun readExpression(expression: KtExpression): Refinement<Unit, ValueFlowRejection> {
        typeOperations.readResult(expression, permit, ::transferExpression)
        return argumentRead
    }

    private fun transferExpression(expression: KtExpression) {
        when (permit()) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return
        }
        if (expression is KtDestructuringDeclarationEntry) {
            bindDestructuringEntry(expression)
            return
        }
        when (val parent = expression.parent) {
            is KtParenthesizedExpression -> transferExpression(parent)
            is KtBinaryExpressionWithTypeRHS -> typeOperations.readOperand(expression, parent, ::transferExpression)
            is KtBinaryExpression -> binaryDestination(expression, parent)
            is KtIsExpression -> Unit
            is KtWhenExpression ->
                if (parent.subjectExpression !== expression)
                    retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
            is KtProperty -> propertyDestination(expression, parent)
            is KtDestructuringDeclaration -> destructuringDestination(expression, parent)
            is KtStringTemplateEntryWithExpression ->
                NativeStringContent(request.source, scope, projection, retained).read(expression, parent)
            is KtValueArgument -> argument(expression, parent)
            is KtQualifiedExpression -> receiver(expression, parent)
            is KtReturnExpression -> returnDestination(expression, parent)
            is KtThrowExpression -> {
                observation.count(IntellijReadCounter.VALUE_FLOW_ABRUPT_REJECTIONS)
                retained.unresolvedAt(ValueFlowUnsupportedCause.ABRUPT_COMPLETION, parent)
            }
            is KtNamedFunction -> functionDestination(expression, parent)
            is KtPropertyAccessor -> getterDestination(expression, parent)
            is KtContainerNodeForControlStructureBody -> ifDestination(expression, parent)
            is KtContainerNode -> containerDestination(expression, parent)
            is KtWhenEntry -> {
                val branch = parent.parent as? KtWhenExpression
                if (branch != null && parent.expression === expression) branchResult(expression, branch)
                else retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
            }
            is KtBlockExpression -> blockDestination(expression, parent)
            else -> retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, parent)
        }
    }

    private fun bindDestructuringEntry(expression: KtDestructuringDeclarationEntry) {
        NativeValueDestructuring(
                source = request.source,
                scope = scope,
                projection = projection,
                reviewed =
                    NativeReviewedComponentScope.Available(
                        request.source.executionOwner,
                        receiverContext(request, scope, projection, allowance),
                    ),
            )
            .bind(
                entry = expression,
                permit = permit,
                consume = { componentBinding(expression) },
                unsupported = { cause, at -> retained.unresolvedAt(cause, at) },
            )
    }

    private fun containerDestination(expression: KtExpression, container: KtContainerNode) {
        when (val control = container.parent) {
            is KtForExpression ->
                if (control.loopRange === expression)
                    NativeValueLoopInput(request.source, scope, projection, retained, permit).range(control)
                else retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
            is KtIfExpression ->
                if (control.condition !== expression)
                    retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
            else -> retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
        }
    }

    private fun destructuringDestination(expression: KtExpression, declaration: KtDestructuringDeclaration) =
        NativeValueDestructuring(
                source = request.source,
                scope = scope,
                projection = projection,
                reviewed =
                    NativeReviewedComponentScope.Available(
                        request.source.executionOwner,
                        receiverContext(request, scope, projection, allowance),
                    ),
            )
            .read(
                expression = expression,
                declaration = declaration,
                permit = permit,
                consume = { retained.emitTarget(it.target, it.kind, it.evidence) },
                unsupported = { cause, at -> retained.unresolvedAt(cause, at) },
            )

    private fun returnDestination(expression: KtExpression, returned: KtReturnExpression) {
        if (returnCrossesFinally(returned, owner)) {
            observation.count(IntellijReadCounter.VALUE_FLOW_FINALLY_REJECTIONS)
            retained.unresolvedAt(ValueFlowUnsupportedCause.FINALLY_UNSUPPORTED, returned)
        } else if (owner is KtFunctionLiteral)
            nativeExplicitCallbackReturn(
                    expression = expression,
                    returned = returned,
                    function = owner,
                    observation = observation,
                    workAllowance = request.budget.resources.workAllowance,
                )
                .onCallbackReturn(
                    { emit(expression, ValueRole.Return, ValueTransferKind.RETURN) },
                    { retained.unresolvedAt(it, returned) },
                )
        else emit(expression, ValueRole.Return, ValueTransferKind.RETURN)
    }

    private fun blockDestination(expression: KtExpression, block: KtBlockExpression) {
        when (val position = tryBranchResultPosition(expression)) {
            is TryBranchResultPosition.Result -> tryBranchResult(expression, position)
            TryBranchResultPosition.Discarded -> Unit
            TryBranchResultPosition.Unavailable ->
                if (owner is KtFunctionLiteral && block === owner.bodyExpression) {
                    if (block.statements.lastOrNull() === expression)
                        request
                            .callbackReturnSemantics(expression, owner, observation)
                            .onCallbackReturn(
                                { emit(expression, ValueRole.Return, ValueTransferKind.RETURN) },
                                ::unresolved,
                            )
                } else if (block.isBranchBody()) {
                    // A braced branch yields its final statement; earlier statement values are discarded.
                    if (block.statements.lastOrNull() === expression) transferExpression(block)
                } else if (block.parent !is KtNamedFunction)
                    retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
        }
    }

    private fun KtBlockExpression.isBranchBody(): Boolean =
        when (val container = parent) {
            is KtContainerNodeForControlStructureBody -> {
                val branch = container.parent as? KtIfExpression
                branch != null && (branch.then === this || branch.`else` === this)
            }
            is KtWhenEntry -> container.expression === this
            else -> false
        }

    private fun componentBinding(entry: KtDestructuringDeclarationEntry) {
        if ((entry.parent as? KtDestructuringDeclaration)?.isVar == true) localVersionDestination(entry)
        else emit(entry, ValueRole.LocalBinding, ValueTransferKind.LOCAL_BINDING)
    }

    private fun propertyDestination(expression: KtExpression, property: KtProperty) {
        if (property.initializer !== expression) {
            retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
            return
        }
        if (property.isLocal && property.isVar) localVersionDestination(property)
        else if (property.isLocal) emit(property, ValueRole.LocalBinding, ValueTransferKind.LOCAL_BINDING)
        else emit(property, ValueRole.PropertyAssignment, ValueTransferKind.PROPERTY_ASSIGNMENT)
    }

    private fun binaryDestination(expression: KtExpression, binary: KtBinaryExpression) {
        if (binary.isLiteralNullPredicateOperand(expression)) return
        if (binary.isReviewedEqualityOperand(expression, observation)) return
        if (!arithmetic.read(expression, binary)) assignmentDestination(expression, binary)
    }

    private fun assignmentDestination(expression: KtExpression, assignment: KtBinaryExpression) {
        if (nativeExternalInfixCall(assignment, observation)) {
            val context = receiverContext(request, scope, projection, allowance)
            when (
                val role =
                    nativeReviewedExternalTupleRole(expression, assignment, request.source.executionOwner, context)
            ) {
                is Refinement.Refined ->
                    when (val selected = role.value) {
                        is ValueRole.Receiver -> retained.emit(expression, selected, ValueTransferKind.RECEIVER)
                        is ValueRole.Argument -> retained.emit(expression, selected, ValueTransferKind.ARGUMENT)
                        else -> retained.unresolvedAt(ValueFlowUnsupportedCause.EXTERNAL_CALL, assignment)
                    }
                is Refinement.Rejected -> retained.unresolvedAt(role.failure, assignment)
            }
        } else if (assignment.right === expression) localVersionDestination(assignment)
        else retained.unresolvedAt(ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW, assignment)
    }

    private fun localVersionDestination(definition: KtExpression) {
        when (
            val admitted =
                nativeLocalValueVersion(
                    definition = definition,
                    execution = request.source.executionOwner,
                    context = receiverContext(request, scope, projection, allowance),
                    permit = permit,
                )
        ) {
            is Refinement.Refined ->
                retained.emit(
                    element = definition,
                    role = ValueRole.LocalBinding,
                    kind = ValueTransferKind.LOCAL_BINDING,
                    evidence = admitted.value.proof.bindingEvidence,
                    localVersion = admitted.value.proof,
                )
            is Refinement.Rejected ->
                if (
                    definition is KtProperty &&
                        admitted.failure in
                            setOf(
                                ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW,
                                ValueFlowUnsupportedCause.NESTED_EXECUTION,
                            )
                )
                    emit(definition, ValueRole.LocalBinding, ValueTransferKind.LOCAL_BINDING)
                else retained.unresolvedLocalVersion(admitted.failure, definition)
        }
    }

    private fun functionDestination(expression: KtExpression, function: KtNamedFunction) {
        if (function.bodyExpression === expression) emit(expression, ValueRole.Return, ValueTransferKind.RETURN)
        else retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
    }

    private fun getterDestination(expression: KtExpression, getter: KtPropertyAccessor) {
        if (getter.isGetter && getter.property === owner && getter.bodyExpression === expression)
            emit(expression, ValueRole.Return, ValueTransferKind.RETURN)
        else retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
    }

    private fun ifDestination(expression: KtExpression, container: KtContainerNodeForControlStructureBody) {
        val branch = container.parent as? KtIfExpression
        if (branch != null && branch.condition !== expression) branchResult(expression, branch)
        else retained.unresolvedAt(ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION, expression)
    }

    private fun branchResult(expression: KtExpression, branch: KtExpression) {
        when (
            val result =
                nativeBranchCarriesValue(expression, branch, observation, request.budget.resources.workAllowance)
        ) {
            is Refinement.Refined -> emit(branch, ValueRole.ExpressionResult, ValueTransferKind.BRANCH_ALTERNATIVE)
            is Refinement.Rejected -> retained.unresolvedAt(result.failure, branch)
        }
    }

    private fun tryBranchResult(expression: KtExpression, position: TryBranchResultPosition.Result) {
        when (
            val evidence =
                NativeTryBranchResult.admit(expression, position, observation, request.budget.resources.workAllowance)
        ) {
            is Refinement.Refined -> {
                val before = retained.edges.size
                emit(
                    position.enclosing,
                    ValueRole.ExpressionResult,
                    ValueTransferKind.BRANCH_ALTERNATIVE,
                    evidence.value,
                )
                if (retained.edges.size > before)
                    observation.count(IntellijReadCounter.VALUE_FLOW_BRANCH_RESULTS_ADMITTED)
            }
            is Refinement.Rejected -> retained.unresolvedAt(evidence.failure, expression)
        }
    }

    private fun argument(expression: KtExpression, argument: KtValueArgument) {
        argumentRead = arguments.read(expression, argument)
    }

    private fun receiver(expression: KtExpression, qualified: KtQualifiedExpression) {
        if (arithmetic.read(expression, qualified)) return
        NativeValueQualifiedReceiver(
                request = request,
                allowance = allowance,
                scope = scope,
                projection = projection,
                retained = retained,
            )
            .read(expression, qualified)
    }

    private fun emit(
        element: PsiElement,
        role: ValueRole,
        kind: ValueTransferKind,
        evidence: ValueTransferEvidence = ValueTransferEvidence.Direct,
    ) = retained.emit(element = element, role = role, kind = kind, evidence = evidence)

    private fun unresolved(cause: ValueFlowUnsupportedCause) = retained.unresolved(cause)
}
