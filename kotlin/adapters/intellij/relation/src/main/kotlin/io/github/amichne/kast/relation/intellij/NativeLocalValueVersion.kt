@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueExecutionOwner
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueLocalVersion
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtUnaryExpression

/** The native inventory remains read-local. Only exact anchors and the admitted execution identity escape. */
internal data class NativeLocalValueVersion(val binding: KtNamedDeclaration, val proof: ValueLocalVersion.Defined)

/** A component's implicit result has the entry anchor; the containing declaration owns its block position. */
private sealed interface NativeVersionBinding {
    val declaration: KtNamedDeclaration
    val statement: KtExpression
    val initialValue: KtExpression

    data class Property(override val declaration: KtProperty, override val initialValue: KtExpression) :
        NativeVersionBinding {
        override val statement: KtExpression
            get() = declaration
    }

    data class Component(
        override val declaration: KtDestructuringDeclarationEntry,
        override val statement: KtDestructuringDeclaration,
    ) : NativeVersionBinding {
        override val initialValue: KtExpression
            get() = declaration
    }
}

internal fun nativeLocalValueVersion(
    definition: PsiElement,
    execution: ValueExecutionOwner,
    context: IntellijCallbackFlowContext,
    permit: () -> Refinement<Unit, ValueFlowUnsupportedCause>,
): Refinement<NativeLocalValueVersion, ValueFlowUnsupportedCause> {
    val expression = definition as? KtExpression ?: return mutableVersionRejected()
    return context.observation.observedAnalyze(expression) {
        val binding = localVersionBinding(expression) ?: return@observedAnalyze mutableVersionRejected()
        val block = binding.statement.parent as? KtBlockExpression ?: return@observedAnalyze mutableVersionRejected()
        val function =
            PsiTreeUtil.getParentOfType(block, KtNamedFunction::class.java)
                ?: return@observedAnalyze mutableVersionRejected()
        if (
            valueNativeOwnership(binding.declaration, function) != NativeValueOwnership.ADMITTED ||
                PsiTreeUtil.getParentOfType(block, KtLoopExpression::class.java) != null ||
                !hasVersionSymbol(binding.declaration)
        )
            return@observedAnalyze mutableVersionRejected()
        val scope =
            NativeLocalWriteScope(
                binding = binding.declaration,
                block = block,
                function = function,
                execution = execution,
                context = context,
                permit = permit,
            )
        val initial = NativeLocalDefinition(binding.declaration, binding.initialValue)
        when (val writes = collectLocalVersionWrites(scope, initial)) {
            is Refinement.Rejected -> writes
            is Refinement.Refined -> scope.localVersionProof(definition, writes.value)
        }
    }
}

internal class NativeLocalWriteScope(
    val binding: KtNamedDeclaration,
    val block: KtBlockExpression,
    val function: KtNamedFunction,
    val execution: ValueExecutionOwner,
    val context: IntellijCallbackFlowContext,
    val permit: () -> Refinement<Unit, ValueFlowUnsupportedCause>,
)

private class NativeLocalDefinition(
    val anchor: KtExpression,
    val rhs: KtExpression,
    val origin: ValueLocalVersion.Origin = ValueLocalVersion.Origin.StraightLine,
) {
    /** Only sibling statements in the admitted block can order outer definitions. */
    val statement =
        when (origin) {
            ValueLocalVersion.Origin.StraightLine -> sourceValueRange(anchor)
            is ValueCapturedAssignment -> origin.occurrence
        }

    fun endOfPrevious(): ValueLocalVersion.End =
        when (origin) {
            ValueLocalVersion.Origin.StraightLine -> ValueLocalVersion.End.NextWrite(statement, sourceValueRange(rhs))
            is ValueCapturedAssignment -> ValueLocalVersion.End.CapturedWrite(origin)
        }

    fun bypassedBy(element: PsiElement): Boolean =
        origin is ValueCapturedAssignment && element is KtReturnExpression && rhs.textRange.contains(element.textRange)
}

private fun KaSession.hasVersionSymbol(binding: KtNamedDeclaration): Boolean {
    val symbol = binding.symbol as? KaLocalVariableSymbol ?: return false
    return !symbol.isVal && !symbol.isLateInit && symbol.returnType !is KaErrorType
}

private fun KaSession.collectLocalVersionWrites(
    scope: NativeLocalWriteScope,
    initial: NativeLocalDefinition,
): Refinement<List<NativeLocalDefinition>, ValueFlowUnsupportedCause> {
    val writes = mutableListOf(initial)
    var admission: Refinement<Unit, ValueFlowUnsupportedCause> = Refinement.Refined(Unit)
    PsiTreeUtil.processElements(scope.block) { element ->
        admission =
            when (val allowed = scope.permit()) {
                is Refinement.Rejected -> allowed
                is Refinement.Refined -> classifyVersionElement(element, scope, writes)
            }
        admission is Refinement.Refined
    }
    return when (val completed = admission) {
        is Refinement.Rejected -> completed
        is Refinement.Refined -> Refinement.Refined(writes)
    }
}

private fun NativeLocalWriteScope.localVersionProof(
    definition: PsiElement,
    writes: List<NativeLocalDefinition>,
): Refinement<NativeLocalValueVersion, ValueFlowUnsupportedCause> {
    val selected =
        if (definition is KtNameReferenceExpression)
            writes
                .filter { it.statement.endExclusive <= definition.textRange.startOffset }
                .maxByOrNull { it.statement.endExclusive }
        else writes.singleOrNull { it.anchor === definition }
    if (selected == null) return mutableVersionRejected()
    val next =
        writes
            .filter { it.statement.startInclusive >= selected.statement.endExclusive }
            .minByOrNull { it.statement.startInclusive }
    val end = next?.endOfPrevious() ?: ValueLocalVersion.End.BlockEnd(sourceValueRange(block))
    val proof =
        when (val origin = selected.origin) {
            ValueLocalVersion.Origin.StraightLine ->
                ValueLocalVersion.Defined.fromCompiler(
                    execution = execution,
                    declaration = sourceValueRange(binding),
                    block = sourceValueRange(block),
                    definition = sourceValueRange(selected.anchor),
                    rhs = sourceValueRange(selected.rhs),
                    end = end,
                )
            is ValueCapturedAssignment ->
                ValueLocalVersion.Defined.fromCapturedAssignment(
                    execution = ValueExecutionOwner.declaration(execution.enclosing),
                    block = sourceValueRange(block),
                    write = origin,
                    end = end,
                )
        }
    if (proof !is Refinement.Refined) return mutableVersionRejected()
    if (definition is KtNameReferenceExpression && !proof.value.admitsRead(sourceValueRange(definition)))
        return mutableVersionRejected()
    return Refinement.Refined(NativeLocalValueVersion(binding, proof.value))
}

private fun KaSession.classifyVersionElement(
    element: PsiElement,
    scope: NativeLocalWriteScope,
    writes: MutableList<NativeLocalDefinition>,
): Refinement<Unit, ValueFlowUnsupportedCause> {
    if (writes.last().bypassedBy(element)) return mutableVersionRejected()
    if (element !is KtNameReferenceExpression || element.getReferencedName() != scope.binding.name)
        return Refinement.Refined(Unit)
    val call = element.resolveCall() as? KaVariableAccessCall
    if (call == null) return mutableVersionRejected()
    if (call.signature.symbol.psi !== scope.binding) return Refinement.Refined(Unit)
    if (element.isCompoundVersionWrite()) return mutableVersionRejected()
    val ownership = valueNativeOwnership(element, scope.function)
    return when (val kind = call.kind) {
        is KaVariableAccessCall.Kind.Read ->
            if (ownership == NativeValueOwnership.ADMITTED) Refinement.Refined(Unit)
            else Refinement.Rejected(ValueFlowUnsupportedCause.NESTED_EXECUTION)
        is KaVariableAccessCall.Kind.Write ->
            when (
                val write = directLocalWrite(element = element, rhs = kind.value, scope = scope, ownership = ownership)
            ) {
                is Refinement.Rejected -> write
                is Refinement.Refined -> {
                    writes += write.value
                    Refinement.Refined(Unit)
                }
            }
    }
}

private fun KaSession.directLocalWrite(
    element: KtNameReferenceExpression,
    rhs: KtExpression?,
    scope: NativeLocalWriteScope,
    ownership: NativeValueOwnership,
): Refinement<NativeLocalDefinition, ValueFlowUnsupportedCause> {
    val assignment = element.parent as? KtBinaryExpression
    if (assignment == null || rhs == null || assignment.operationToken != KtTokens.EQ) return mutableVersionRejected()
    if (assignment.left !== element || assignment.right !== rhs) return mutableVersionRejected()
    return when (ownership) {
        NativeValueOwnership.ADMITTED ->
            if (assignment.parent === scope.block) Refinement.Refined(NativeLocalDefinition(assignment, rhs))
            else mutableVersionRejected()
        NativeValueOwnership.NESTED ->
            when (val captured = nativeCapturedLocalAssignment(scope, assignment, rhs)) {
                is Refinement.Refined -> Refinement.Refined(NativeLocalDefinition(assignment, rhs, captured.value))
                is Refinement.Rejected -> captured
            }
        NativeValueOwnership.UNAVAILABLE -> Refinement.Rejected(ValueFlowUnsupportedCause.NESTED_EXECUTION)
    }
}

/** Control syntax cannot invalidate a definition by itself; only an actual write to this binding can. */
private fun KtNameReferenceExpression.isCompoundVersionWrite(): Boolean {
    var operand: PsiElement = this
    while (operand.parent is KtParenthesizedExpression) operand = operand.parent
    return when (val operation = operand.parent) {
        is KtBinaryExpression ->
            operation.left === operand && operation.operationToken in KtTokens.AUGMENTED_ASSIGNMENTS
        is KtUnaryExpression ->
            operation.operationToken == KtTokens.PLUSPLUS || operation.operationToken == KtTokens.MINUSMINUS
        else -> false
    }
}

private fun KaSession.localVersionBinding(expression: KtExpression): NativeVersionBinding? =
    when (expression) {
        is KtProperty,
        is KtDestructuringDeclarationEntry -> versionBindingDeclaration(expression)
        is KtNameReferenceExpression -> {
            val call = expression.resolveCall() as? KaVariableAccessCall
            if (call?.kind is KaVariableAccessCall.Kind.Read) versionBindingDeclaration(call.signature.symbol.psi)
            else null
        }
        is KtBinaryExpression -> {
            val left = expression.left as? KtNameReferenceExpression
            val call = left?.resolveCall() as? KaVariableAccessCall
            if (
                expression.operationToken == KtTokens.EQ &&
                    (call?.kind as? KaVariableAccessCall.Kind.Write)?.value === expression.right
            )
                versionBindingDeclaration(call?.signature?.symbol?.psi)
            else null
        }
        else -> null
    }

private fun versionBindingDeclaration(declaration: PsiElement?): NativeVersionBinding? =
    when (declaration) {
        is KtProperty -> {
            val initializer = declaration.initializer
            if (!declaration.isLocal || !declaration.isVar || declaration.hasDelegate()) null
            else initializer?.let { NativeVersionBinding.Property(declaration, it) }
        }
        is KtDestructuringDeclarationEntry -> {
            val statement = declaration.parent as? KtDestructuringDeclaration
            if (statement == null || !statement.isVar || statement.initializer == null) null
            else if (declaration.name == "_") null else NativeVersionBinding.Component(declaration, statement)
        }
        else -> null
    }

internal fun nativeLocalVersionRead(
    element: PsiElement,
    binding: KtNamedDeclaration,
    observation: IntellijReadObservation,
): Boolean =
    element is KtNameReferenceExpression &&
        observation.observedAnalyze(element) {
            val call = element.resolveCall() as? KaVariableAccessCall
            call?.signature?.symbol?.psi === binding && call.kind is KaVariableAccessCall.Kind.Read
        }

private fun mutableVersionRejected(): Refinement.Rejected<ValueFlowUnsupportedCause> =
    Refinement.Rejected(ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW)
