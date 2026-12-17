package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.contract.ImmutableCallbackValueOrigin
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression

/** Bounded native proof attached to callback observations without changing named-call ownership. */
internal fun readCallbackInvocationFlow(
    boundary: PsiElement,
    lexicalOwner: CompilerGroundedSymbolEvidence,
    scope: CompiledRelationScope,
    projection: IntellijK2RelationProjection,
    admitWork: () -> CallbackWorkAdmission,
    summaries: CallbackParameterSummaries,
    callbackExpiry: () -> CallbackExpiryAdmission,
): CallbackInvocationFlowRead {
    val context =
        IntellijCallbackFlowContext(
            scope = scope,
            projection = projection,
            admitWork = admitWork,
            observation = summaries.observation,
            callbackExpiry = callbackExpiry,
        )
    when (val allowed = context.permit()) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return CallbackInvocationFlowRead.Unavailable(allowed.failure)
    }
    val literal =
        boundary as? KtFunction
            ?: return CallbackInvocationFlowRead.Unavailable(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
    val body =
        context.anonymous(literal)
            ?: return CallbackInvocationFlowRead.Unavailable(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
    return NativeCallbackInvocationFlow(
            context = context,
            lexicalOwner = lexicalOwner,
            summaries = summaries,
            literal = literal,
            body = body,
            effects = summaries.effects,
        )
        .read()
}

internal class NativeCallbackInvocationFlow(
    private val context: IntellijCallbackFlowContext,
    private val lexicalOwner: CompilerGroundedSymbolEvidence,
    private val summaries: CallbackParameterSummaries,
    private val literal: KtFunction,
    private val body: RelationCallableBody.Anonymous,
    private val effects: DeclaredCallbackEffects = DeclaredCallbackEffects.None,
) {
    fun read(): CallbackInvocationFlowRead {
        val prepared = IntellijCallbackBindingReader(context, lexicalOwner).prepare(literal)
        val binding =
            when (prepared) {
                is CallbackBindingPreparation.Prepared -> prepared.value.binding
                is CallbackBindingPreparation.Direct -> CallbackBindingEvidence.Direct(prepared.binding)
                is CallbackBindingPreparation.DeferredDependency ->
                    CallbackBindingEvidence.DeferredDependency(prepared.binding)
                is CallbackBindingPreparation.DependencyContract ->
                    CallbackBindingEvidence.DependencyContract(prepared.binding)
                is CallbackBindingPreparation.Unavailable -> CallbackBindingEvidence.Unavailable(prepared.cause)
                is CallbackBindingPreparation.ContractRejected ->
                    return CallbackInvocationFlowRead.ContractRejected(prepared.cause)
            }
        val compiled =
            summaries.bodyReads.read(
                body = body,
                binding = binding,
                basis = context.scope.request.subject.lease.identity,
            ) {
                readPrepared(prepared)
            }
        return declared(compiled)
    }

    /**
     * Applies a set rule after the compiler-only read, so no rule reaches a shared summary. An inline parameter or a
     * compiler proof keeps precedence; a refuting read keeps the rule in its evidence and fails closed.
     */
    private fun declared(compiled: CallbackInvocationFlowRead): CallbackInvocationFlowRead {
        val supply = context.declaredSupply(literal, effects) ?: return compiled
        if (supply.inline) return compiled
        val effect =
            when (val declared = supply.rule.effect) {
                is DeclaredCallbackEffect.InPlace -> declared
                is DeclaredCallbackEffect.InvokedBy -> return invokedBy(compiled, supply, declared)
            }
        val verdict = compiled.declaredVerdict(effect)
        val contract =
            when (verdict) {
                DeclaredCallbackEffectVerdict.CompilerProven,
                DeclaredCallbackEffectVerdict.StillFailing -> return compiled
                DeclaredCallbackEffectVerdict.Closable,
                is DeclaredCallbackEffectVerdict.Contradicted ->
                    when (val built = context.declaredContract(supply)) {
                        is Refinement.Refined -> built.value
                        is Refinement.Rejected -> return compiled
                    }
            }
        return when (verdict) {
            DeclaredCallbackEffectVerdict.Closable -> dependency(contract)
            is DeclaredCallbackEffectVerdict.Contradicted ->
                context.observed(
                    body = body,
                    binding = CallbackBindingEvidence.DependencyContract(contract),
                    invocations = emptyList(),
                    obligations = verdict.evidence + CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED,
                    scan = io.github.amichne.kast.relation.contract.CallbackInvocationScan.INCOMPLETE,
                )
            DeclaredCallbackEffectVerdict.CompilerProven,
            DeclaredCallbackEffectVerdict.StillFailing -> compiled
        }
    }

    /** Closes an escaping parameter with the member the rule names; a refuting read keeps the rule and fails. */
    private fun invokedBy(
        compiled: CallbackInvocationFlowRead,
        supply: DeclaredCallbackSupply,
        effect: DeclaredCallbackEffect.InvokedBy,
    ): CallbackInvocationFlowRead {
        val verdict = compiled.invokedByVerdict()
        val (obligations, scan) =
            when (verdict) {
                DeclaredCallbackEffectVerdict.CompilerProven,
                DeclaredCallbackEffectVerdict.StillFailing -> return compiled
                DeclaredCallbackEffectVerdict.Closable ->
                    emptySet<CallbackInvocationFlowCause>() to
                        io.github.amichne.kast.relation.contract.CallbackInvocationScan.EXHAUSTIVE
                is DeclaredCallbackEffectVerdict.Contradicted ->
                    verdict.evidence + CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED to
                        io.github.amichne.kast.relation.contract.CallbackInvocationScan.INCOMPLETE
            }
        val binding =
            when (val built = context.declaredInvoker(supply, effect)) {
                is Refinement.Refined -> built.value
                is Refinement.Rejected -> return compiled
            }
        return context.observed(
            body = body,
            binding = CallbackBindingEvidence.DeclaredInvoker(binding),
            invocations = emptyList(),
            obligations = obligations,
            scan = scan,
        )
    }

    private fun readPrepared(prepared: CallbackBindingPreparation): CallbackInvocationFlowRead =
        when (prepared) {
            is CallbackBindingPreparation.Unavailable -> unavailable(prepared.cause)
            is CallbackBindingPreparation.ContractRejected ->
                CallbackInvocationFlowRead.ContractRejected(prepared.cause)
            is CallbackBindingPreparation.Direct ->
                readDirectCallbackFlow(
                    context = context,
                    prepared = prepared,
                    body = body,
                    lexicalOwner = lexicalOwner,
                    summaries = summaries,
                )
            is CallbackBindingPreparation.DeferredDependency ->
                context.observed(
                    body = body,
                    binding =
                        io.github.amichne.kast.relation.contract.CallbackBindingEvidence.DeferredDependency(
                            prepared.binding
                        ),
                    invocations = emptyList(),
                    obligations = emptySet(),
                    scan = io.github.amichne.kast.relation.contract.CallbackInvocationScan.EXHAUSTIVE,
                )
            is CallbackBindingPreparation.DependencyContract -> dependency(prepared.binding)
            is CallbackBindingPreparation.Prepared -> prepared(prepared.value)
        }

    private fun dependency(
        binding: io.github.amichne.kast.relation.contract.CallbackDependencyContract
    ): CallbackInvocationFlowRead {
        val owner = binding.owner
        val obligations =
            if (owner is RelationCallableBody.Anonymous) setOf(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION)
            else emptySet()
        fun observed() =
            context.observed(
                body = body,
                binding = CallbackBindingEvidence.DependencyContract(binding),
                invocations = emptyList(),
                obligations = obligations,
                scan = io.github.amichne.kast.relation.contract.CallbackInvocationScan.EXHAUSTIVE,
            )
        if (owner !is RelationCallableBody.Anonymous) return observed()
        val ownerLiteral =
            (literal.parent.nearestDeclaration() as? ContainingDeclaration.Deferred)?.boundary
                ?: return CallbackInvocationFlowRead.Unavailable(
                    CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE
                )
        val enclosing =
            context.endpoint(lexicalOwner)
                ?: return CallbackInvocationFlowRead.Unavailable(
                    CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE
                )
        val ownerBinding =
            when (
                // The owner runs this lambda, so the rule that closes the owner's own callable applies here too.
                val read =
                    IntellijCallbackOwnerBindingReader(context, summaries, effects).read(ownerLiteral, owner, enclosing)
            ) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return CallbackInvocationFlowRead.ContractRejected(read.failure)
            }
        when (val allowed = summaries.retention.admitOwner(ownerBinding)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return CallbackInvocationFlowRead.Unavailable(allowed.failure)
        }
        return when (val read = observed()) {
            is CallbackInvocationFlowRead.Observed ->
                when (val admitted = read.flow.withOwnerBindings(listOf(ownerBinding))) {
                    is Refinement.Refined -> CallbackInvocationFlowRead.Observed(admitted.value)
                    is Refinement.Rejected -> CallbackInvocationFlowRead.ContractRejected(admitted.failure)
                }
            is CallbackInvocationFlowRead.Immutable,
            is CallbackInvocationFlowRead.Unavailable,
            is CallbackInvocationFlowRead.ContractRejected -> read
        }
    }

    private fun unavailable(cause: CallbackInvocationFlowCause): CallbackInvocationFlowRead {
        if (
            cause !in
                setOf(
                    CallbackInvocationFlowCause.STORED_CALLBACK,
                    CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY,
                    CallbackInvocationFlowCause.RETURNED_CALLBACK,
                )
        )
            return context.unavailableCallbackSupply(
                literal = literal,
                body = body,
                lexicalOwner = lexicalOwner,
                cause = cause,
                summaries = summaries,
            )
        val expression =
            expression()
                ?: return context.unavailableCallbackSupply(
                    literal = literal,
                    body = body,
                    lexicalOwner = lexicalOwner,
                    cause = cause,
                    summaries = summaries,
                )
        return immutable(expression)
    }

    private fun prepared(value: PreparedCallbackFlow): CallbackInvocationFlowRead {
        if (value.origin is PreparedCallbackOrigin.Default) {
            return when (
                val read =
                    IntellijImmutableCallbackFlowReader(context, summaries)
                        .readDefault(value, ImmutableCallbackValueOrigin.Anonymous(body))
            ) {
                is Refinement.Refined -> CallbackInvocationFlowRead.Immutable(read.value)
                is Refinement.Rejected -> CallbackInvocationFlowRead.ContractRejected(read.failure)
            }
        }
        if (!returnsCallable(value.function, context.observation))
            return IntellijCallbackFlowRead(context = context, prepared = value, body = body, summaries = summaries)
                .read()
        val expression =
            expression()
                ?: return CallbackInvocationFlowRead.Unavailable(
                    CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE
                )
        return immutable(expression)
    }

    private fun immutable(expression: KtExpression): CallbackInvocationFlowRead =
        when (
            val read =
                IntellijImmutableCallbackFlowReader(context, summaries)
                    .read(expression, lexicalOwner, ImmutableCallbackValueOrigin.Anonymous(body))
        ) {
            is Refinement.Refined -> CallbackInvocationFlowRead.Immutable(read.value)
            is Refinement.Rejected -> CallbackInvocationFlowRead.ContractRejected(read.failure)
        }

    private fun expression(): KtExpression? =
        if (literal is KtFunctionLiteral) literal.parent as? KtLambdaExpression else literal as? KtExpression
}
