@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.ValueCallFrame
import io.github.amichne.kast.relation.contract.ValueCallStack
import io.github.amichne.kast.relation.contract.ValueExecutionContext
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueInvocation
import io.github.amichne.kast.relation.contract.ValueSourceOperation
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferKind
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.idea.references.KtForLoopInReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtNamedFunction

/** Native callers come from actual references to the declaration or its compiler-proven overridden declarations. */
internal class NativeValueSourceReturns(
    private val request: ValueFlowRequest,
    private val scope: CompiledRelationScope,
    private val projection: IntellijK2RelationProjection,
    private val allowance: IntellijRelationAllowance,
) {
    private val source = request.source
    private val frames = NativeValueCallerFrames(source, scope, projection)
    val isMatched: Boolean
        get() = source.callStack.frames.isNotEmpty()

    val isCallback: Boolean
        get() = source.executionOwner.context is ValueExecutionContext.Callback

    val isReviewedCallback: Boolean
        get() = source.executionOwner.context is ValueExecutionContext.ReviewedCallback

    val isDeclaredCallback: Boolean
        get() = source.executionOwner.context is ValueExecutionContext.DeclaredCallback

    fun declaredCallback(owner: PsiElement, consume: (NativeValueReturnEffect) -> Boolean): Boolean =
        consume(nativeDeclaredCallbackReturn(request, scope, projection, allowance, owner))

    fun reviewedCallback(owner: PsiElement, consume: (NativeValueReturnEffect) -> Boolean): Boolean =
        consume(nativeReviewedCallbackReturn(request, scope, projection, allowance, owner))

    fun callback(permit: () -> Boolean, consume: (NativeValueReturnEffect) -> Boolean): Boolean {
        val context = source.executionOwner.context as? ValueExecutionContext.Callback ?: return consume(unsupported())
        return permit() &&
            consume(NativeValueReturnEffect.Transfer(nativeCallbackSourceReturn(source, context.selectedInvocation)))
    }

    fun matched(consume: (NativeValueReturnEffect) -> Boolean): Boolean {
        val expected = source.callStack.frames.lastOrNull() ?: return consume(unsupported())
        if (source.executionOwner != expected.callee) return consume(unsupported())
        val invocation =
            when (val value = matchedInvocation(expected.invocation)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return consume(NativeValueReturnEffect.Transfer(value))
            }
        if (invocation != expected.invocation) return consume(unsupported())
        val retained = expected.target as? io.github.amichne.kast.relation.contract.ValueCallTarget.Implementation
        val selected =
            if (retained == null) target(invocation.callable)
            else Refinement.Refined(NativeValueCallerTarget.Implementation(invocation.callable, retained.dispatch))
        val target =
            when (val value = selected) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return consume(value.failure)
            }
        if (!announce(target, consume)) return false
        return consume(outcome(matchedTransfer(expected, invocation, target), target))
    }

    private fun matchedInvocation(expected: ValueInvocation): Refinement<ValueInvocation, ValueFlowUnsupportedCause> {
        val host =
            when (val native = projection.subject(scope, expected.enclosing)) {
                is IntellijRelationSubjectLookup.Found -> native.declaration
                is IntellijRelationSubjectLookup.Rejected -> return returnRejected()
            }
        if (host is com.intellij.psi.PsiMethod) {
            val call =
                host.exactJavaValueElement(expected.range) as? com.intellij.psi.PsiMethodCallExpression
                    ?: return returnRejected()
            val selected =
                when (val admitted = NativeJavaStaticCall.resolve(call)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return Refinement.Rejected(admitted.failure.flow)
                }
            val execution =
                when (val value = nativeValueExecutionOwner(call, host, expected.enclosing)) {
                    is Refinement.Refined -> value.value.owner
                    is Refinement.Rejected -> return returnRejected()
                }
            return selected.invocation(execution, scope, projection)
        }
        val expression = host.exactValueElement(expected.range) ?: return returnRejected()
        val function =
            when (val native = projection.subject(scope, expected.callable)) {
                is IntellijRelationSubjectLookup.Found -> native.declaration as? KtNamedFunction
                is IntellijRelationSubjectLookup.Rejected -> null
            }
        val call = expression.nativeSelectedValueCallSyntax(function, projection) ?: return returnRejected()
        return frames.invocation(
            call = call,
            host = host,
            enclosing = expected.enclosing,
            expectedOwner = expected.executionOwner,
            allowance = allowance,
        )
    }

    private fun matchedTransfer(
        expected: ValueCallFrame,
        invocation: ValueInvocation,
        target: NativeValueCallerTarget,
    ): Refinement<ValueTransfer, ValueFlowUnsupportedCause> {
        val frame =
            when (val value = frames.frame(invocation, target)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return value
            }
        if (frame != expected) return returnRejected()
        val stack =
            when (val value = source.callStack.exit(frame)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return returnRejected()
            }
        return returned(frame, stack, ValueSourceOperation.Return(frame))
    }

    fun forEachCaller(
        owner: PsiNamedElement,
        permit: () -> Boolean,
        consume: (NativeValueReturnEffect) -> Boolean,
    ): Boolean {
        val inventory = overridden(owner, permit)
        for (declaration in (listOf(owner) + inventory.declarations).distinctBy { it.originalElement }) {
            if (!forDeclaration(declaration, permit, consume)) return false
        }
        return when (inventory) {
            is NativeValueOverrideInventory.Complete -> true
            is NativeValueOverrideInventory.Partial -> false
            is NativeValueOverrideInventory.Unsupported -> {
                val _ = consume(unsupported(ValueFlowUnsupportedCause.UNRESOLVED_REFERENCE))
                false
            }
        }
    }

    private fun overridden(owner: PsiNamedElement, permit: () -> Boolean): NativeValueOverrideInventory {
        if (owner !is KtNamedFunction) return NativeValueOverrideInventory.Complete(emptyList())
        return projection.observation.observedAnalyze(owner) {
            val declarations = mutableListOf<PsiNamedElement>()
            for (symbol in owner.symbol.allOverriddenSymbols) {
                if (!permit()) return@observedAnalyze NativeValueOverrideInventory.Partial(declarations)
                val declaration =
                    symbol.psi as? PsiNamedElement
                        ?: return@observedAnalyze NativeValueOverrideInventory.Unsupported(declarations)
                declarations += declaration
            }
            NativeValueOverrideInventory.Complete(declarations)
        }
    }

    private fun forDeclaration(
        declaration: PsiNamedElement,
        permit: () -> Boolean,
        consume: (NativeValueReturnEffect) -> Boolean,
    ): Boolean {
        if (!permit()) return false
        val callable =
            when (
                val value =
                    nativeValueCallableEndpoint(
                        declaration = declaration,
                        enclosing = source.enclosing,
                        scope = scope,
                        projection = projection,
                    )
            ) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return consume(NativeValueReturnEffect.Transfer(value))
            }
        val selected by lazy(LazyThreadSafetyMode.NONE) { target(callable) }
        return NativeValueCallerReferences(
                request = request,
                scope = scope,
                projection = projection,
                allowance = allowance,
            )
            .read(
                declaration = declaration,
                callable = callable,
                process = { reference ->
                    caller(
                        reference = reference,
                        callable = callable,
                        permit = permit,
                        consume = consume,
                        selected = { selected },
                    )
                },
                consume = consume,
            )
    }

    private fun caller(
        reference: PsiReference,
        callable: RelationEndpoint,
        permit: () -> Boolean,
        consume: (NativeValueReturnEffect) -> Boolean,
        selected: () -> Refinement<NativeValueCallerTarget, NativeValueReturnEffect>,
    ): Boolean {
        if (!permit()) return false
        val invocation =
            when (val value = seedInvocation(reference, callable)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return consume(NativeValueReturnEffect.Transfer(value))
            }
        if (invocation.callable.valueIdentity != callable.valueIdentity) return consume(unsupported())
        return when (val value = selected()) {
            is Refinement.Refined ->
                announce(value.value, consume) && consume(outcome(seedReturn(invocation, value.value), value.value))
            is Refinement.Rejected -> consume(value.failure)
        }
    }

    private fun target(callable: RelationEndpoint): Refinement<NativeValueCallerTarget, NativeValueReturnEffect> =
        when (
            val dispatch =
                NativeValueImplementationDispatch(
                        request = request,
                        scope = scope,
                        projection = projection,
                        allowance = allowance,
                    )
                    .forCallable(callable)
        ) {
            NativeValueArgumentDispatch.Direct -> Refinement.Refined(NativeValueCallerTarget.Direct(callable))
            is NativeValueArgumentDispatch.Implementations ->
                Refinement.Refined(NativeValueCallerTarget.Implementation(callable, dispatch.evidence))
            is NativeValueArgumentDispatch.Unsupported -> Refinement.Rejected(unsupported(dispatch.cause))
            is NativeValueArgumentDispatch.Rejected ->
                Refinement.Rejected(
                    NativeValueReturnEffect.Rejected(
                        dispatch.cause,
                        io.github.amichne.kast.relation.contract.ValueNativeRelationOrigin.IMPLEMENTATION_DISPATCH,
                    )
                )
        }

    private fun announce(target: NativeValueCallerTarget, consume: (NativeValueReturnEffect) -> Boolean): Boolean =
        when (target) {
            is NativeValueCallerTarget.Direct -> true
            is NativeValueCallerTarget.Implementation -> consume(NativeValueReturnEffect.Dispatch(target.dispatch))
        }

    private fun seedInvocation(
        reference: PsiReference,
        callable: RelationEndpoint,
    ): Refinement<ValueInvocation, ValueFlowUnsupportedCause> {
        val function =
            when (val native = projection.subject(scope, callable)) {
                is IntellijRelationSubjectLookup.Found -> native.declaration as? KtNamedFunction
                is IntellijRelationSubjectLookup.Rejected -> null
            }
        val call = nativeCallerSyntax(reference, function) ?: return returnRejected()
        val lexicalAnchor = if (call is NativeValueCallSyntax.Component) call.entry.parent else call.anchor
        val lexical =
            when (val value = lexicalAnchor.nearestDeclaration()) {
                is ContainingDeclaration.Deferred -> value.enclosingDeclaration()
                is ContainingDeclaration.Found,
                ContainingDeclaration.Unsupported -> value
            }
                as? ContainingDeclaration.Found ?: return returnRejected()
        val enclosing =
            when (
                val value =
                    nativeValueCallableEndpoint(
                        declaration = lexical.declaration,
                        enclosing = source.enclosing,
                        scope = scope,
                        projection = projection,
                    )
            ) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return value
            }
        return frames.initialInvocation(
            call = call,
            host = lexical.declaration,
            enclosing = enclosing,
            allowance = allowance,
        )
    }

    private fun seedReturn(
        invocation: ValueInvocation,
        target: NativeValueCallerTarget,
    ): Refinement<ValueTransfer, ValueFlowUnsupportedCause> =
        when (val frame = frames.frame(invocation, target)) {
            is Refinement.Refined ->
                returned(frame.value, source.callStack, ValueSourceOperation.SeedReturn(frame.value))
            is Refinement.Rejected -> frame
        }

    private fun returned(
        frame: ValueCallFrame,
        stack: ValueCallStack,
        operation: ValueSourceOperation,
    ): Refinement<ValueTransfer, ValueFlowUnsupportedCause> {
        val result =
            when (
                val value =
                    nativeInvocationResultSite(frame.invocation, scope, projection) {
                        allowance.permitDestructuring(scope)
                    }
            ) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return value
            }
        val target =
            when (val value = result.withState(source.valuePath, stack, source.conditions)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected -> return returnRejected()
            }
        return sourceTransfer(
            source = source,
            target = target,
            kind = ValueTransferKind.SOURCE_CALL_RETURN,
            operation = operation,
        )
    }
}

private fun nativeCallerSyntax(reference: PsiReference, expected: KtNamedFunction?): NativeValueCallSyntax? {
    if (reference is KtForLoopInReference) {
        val loop = reference.element as? KtForExpression ?: return null
        return loop.nativeValueCallSyntax(expected)
    }
    val entry = PsiTreeUtil.getParentOfType(reference.element, KtDestructuringDeclarationEntry::class.java, false)
    if (entry != null) return entry.nativeValueCallSyntax()
    val call = PsiTreeUtil.getParentOfType(reference.element, KtCallExpression::class.java, false) ?: return null
    if (call.calleeExpression?.textRange?.contains(reference.element.textRange) != true) return null
    return NativeValueCallSyntax.Explicit(call)
}

private fun outcome(
    result: Refinement<ValueTransfer, ValueFlowUnsupportedCause>,
    target: NativeValueCallerTarget,
): NativeValueReturnEffect =
    if (result is Refinement.Rejected && target is NativeValueCallerTarget.Implementation)
        NativeValueReturnEffect.UnsupportedDispatch(result.failure, target.dispatch)
    else NativeValueReturnEffect.Transfer(result)

private fun returnRejected(): Refinement.Rejected<ValueFlowUnsupportedCause> =
    Refinement.Rejected(ValueFlowUnsupportedCause.UNSUPPORTED_RETURN)

private fun unsupported(
    cause: ValueFlowUnsupportedCause = ValueFlowUnsupportedCause.UNSUPPORTED_RETURN
): NativeValueReturnEffect = NativeValueReturnEffect.Transfer(Refinement.Rejected(cause))

private sealed interface NativeValueOverrideInventory {
    val declarations: List<PsiNamedElement>

    data class Complete(override val declarations: List<PsiNamedElement>) : NativeValueOverrideInventory

    data class Partial(override val declarations: List<PsiNamedElement>) : NativeValueOverrideInventory

    data class Unsupported(override val declarations: List<PsiNamedElement>) : NativeValueOverrideInventory
}
