@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
import io.github.amichne.kast.relation.contract.CallbackDependencyContractProvenance
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import java.nio.file.Path
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * The lease, scope model, and budget of a query on this read, which `kast declared-effects check` reads each rule with.
 */
class CallbackEffectRuleCheckRead(
    val authority: SemanticReadAuthority,
    val model: WorkspaceSearchScopeModel,
    val budget: RelationBudget,
    val limits: ReadLimits,
    val observation: IntellijReadObservation = IntellijReadObservation.None,
)

/**
 * Reads one bound rule's parameter as a query reads the parameter a call maps, with the formal checks a query makes
 * first: the rule's function and an `INVOKED_BY` member must ground, an inline parameter keeps the compiler's answer,
 * and the parameter must take a lambda. Runs inside the binder's read action.
 */
internal fun CallbackEffectRuleCheckRead.ruleCheck(
    project: Project,
    declaration: RuleCallable?,
    bound: CallbackEffectRuleBinding.Bound,
): EffectRuleCheck =
    when (declaration) {
        null -> unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
        is RuleCallable.Kotlin -> kotlinRuleCheck(project, declaration.function, bound)
        is RuleCallable.Java -> javaRuleCheck(declaration.method, bound)
    }

private fun CallbackEffectRuleCheckRead.kotlinRuleCheck(
    project: Project,
    function: KtNamedFunction,
    bound: CallbackEffectRuleBinding.Bound,
): EffectRuleCheck {
    val target = CallbackTargetRead(authority.workspaceRoot, observation, budget.resources.workAllowance)
    val formal =
        when (bound.origin) {
            CallbackEffectRuleOrigin.WORKSPACE ->
                observation.observedAnalyze(function) {
                    (function.symbol as? KaNamedFunctionSymbol)?.let { formal(target, function, it, bound) }
                }
            CallbackEffectRuleOrigin.LIBRARY -> libraryFormal(project, target, function, bound)
        } ?: return unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    val evidence =
        when (formal) {
            is RuleFormal.Decided -> return formal.check
            is RuleFormal.Library -> formal.evidence
            RuleFormal.Workspace ->
                when (val read = workspaceEvidence(project, function, bound)) {
                    is Refinement.Refined -> read.value
                    is Refinement.Rejected -> return unproven(read.failure)
                }
        }
    return when (val effect = bound.declared.effect) {
        is DeclaredCallbackEffect.InPlace -> evidence.ruleCheck(effect)
        is DeclaredCallbackEffect.InvokedBy -> evidence.invokerRuleCheck(function, effect, target)
    }
}

/**
 * A compiled Java method declares no contract and no inline parameter, so a query reads the SAM-converted lambda it
 * takes as an external callable, which an in-place rule closes. A query grounds no invoker from a Java declaration.
 */
private fun CallbackEffectRuleCheckRead.javaRuleCheck(
    method: PsiMethod,
    bound: CallbackEffectRuleBinding.Bound,
): EffectRuleCheck {
    val target = CallbackTargetRead(authority.workspaceRoot, observation, budget.resources.workAllowance)
    val type =
        method.containingClass ?: return unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    val takesLambda =
        observation.observedAnalyze(type.kaModule(null)) {
            val symbol =
                javaMethods(type, Name.identifier(method.name)).singleOrNull { identifies(it, bound) }
                    ?: return@observedAnalyze null
            val parameter =
                symbol.valueParameters.getOrNull(bound.declared.position.value) ?: return@observedAnalyze null
            if (supplyTarget(target, symbol, method) == null) return@observedAnalyze null
            takesLambda(parameter)
        } ?: return unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    if (!takesLambda) return unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.NOT_A_FUNCTION_PARAMETER)
    return when (val effect = bound.declared.effect) {
        is DeclaredCallbackEffect.InPlace ->
            DeclaredCallbackEffectEvidence.Unavailable(CallbackInvocationFlowCause.EXTERNAL_CALLABLE).ruleCheck(effect)
        is DeclaredCallbackEffect.InvokedBy ->
            unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    }
}

/**
 * Whether the compiler inlines a lambda supplied to [parameter]. Each reader of an inline parameter asks this function,
 * because the modifiers alone do not decide it.
 */
internal fun inlinesCallback(symbol: KaNamedFunctionSymbol, parameter: KaValueParameterSymbol): Boolean =
    classifyInlineCallback(
        inlineFunction = symbol.isInline,
        noinlineParameter = parameter.isNoinline,
        crossinlineParameter = parameter.isCrossinline,
        functionParameter = parameter.isFunctionParameter(),
    ) == InlineCallbackClassification.INLINE

/**
 * Whether the parameter itself has a function type. A SAM-converted lambda is an interface instance, and a reflection
 * type such as `KFunction1` is an object. For a `vararg` parameter, `returnType` is the type of one element, but the
 * function receives an array, which it can store.
 */
private fun KaValueParameterSymbol.isFunctionParameter(): Boolean =
    !isVararg && (returnType as? KaFunctionType)?.isReflectType == false

/** A lambda binds to a function-typed parameter, or SAM-converts to a functional interface one. */
private fun KaSession.takesLambda(parameter: KaValueParameterSymbol): Boolean =
    parameter.returnType is KaFunctionType || parameter.returnType.isFunctionalInterface

/** A library invoker names no workspace caller, so a query keeps the compiler's cause. */
private fun DeclaredCallbackEffectEvidence.invokerRuleCheck(
    function: KtNamedFunction,
    effect: DeclaredCallbackEffect.InvokedBy,
    target: CallbackTargetRead,
): EffectRuleCheck =
    when (val grounded = groundedInvoker(function, effect, target)) {
        is Refinement.Refined ->
            if (grounded.value.inWorkspace()) ruleCheck(effect)
            else unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED)
        is Refinement.Rejected ->
            if (grounded.failure == CallbackInvocationFlowCause.WORK_LIMIT_REACHED)
                unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.WORK_LIMIT_REACHED)
            else unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    }

private sealed interface RuleFormal {
    data class Decided(val check: EffectRuleCheck) : RuleFormal

    data class Library(val evidence: DeclaredCallbackEffectEvidence) : RuleFormal

    data object Workspace : RuleFormal
}

/**
 * A library rule's callable as a workspace call resolves it. K2 reads the binder's decompiled declaration as source,
 * without its compiled contract, so the check resolves the callable from a workspace file, as a query's call does.
 */
private fun CallbackEffectRuleCheckRead.libraryFormal(
    project: Project,
    target: CallbackTargetRead,
    function: KtNamedFunction,
    bound: CallbackEffectRuleBinding.Bound,
): RuleFormal? =
    useSiteFiles(project).firstNotNullOfOrNull { file ->
        observation.observedAnalyze(file) {
            compiledSymbol(function, bound)?.let { formal(target, function, it, bound) }
        }
    }

/** One Kotlin file from each workspace source root, in model order, read only as far as the first one. */
private fun CallbackEffectRuleCheckRead.useSiteFiles(project: Project): Sequence<KtFile> =
    model.sourceRoots.asSequence().mapNotNull { owner ->
        val root =
            LocalFileSystem.getInstance().findFileByNioFile(Path.of(owner.sourceRoot.value)) ?: return@mapNotNull null
        var found: KtFile? = null
        VfsUtilCore.iterateChildrenRecursively(root, null) { file ->
            ProgressManager.checkCanceled()
            if (!file.isDirectory && file.extension == "kt")
                found = PsiManager.getInstance(project).findFile(file) as? KtFile
            found == null
        }
        found
    }

/** The one callable named like [function] whose compiler identity is the rule's, resolved from this use site. */
private fun KaSession.compiledSymbol(
    function: KtNamedFunction,
    bound: CallbackEffectRuleBinding.Bound,
): KaNamedFunctionSymbol? {
    val name = function.nameAsName ?: return null
    val owner = function.containingClassOrObject
    val callables =
        if (owner == null) findTopLevelCallables(function.containingKtFile.packageFqName, name)
        else findClass(owner.getClassId() ?: return null)?.declaredMemberScope?.callables(name) ?: return null
    return callables.filterIsInstance<KaNamedFunctionSymbol>().filter { identifies(it, bound) }.toList().singleOrNull()
}

/** Whether [symbol] is the callable the rule bound, by compiler identity. */
private fun KaSession.identifies(symbol: KaNamedFunctionSymbol, bound: CallbackEffectRuleBinding.Bound): Boolean =
    when (val projected = symbol.compilerProjection(this)) {
        is IntellijCompilerProjectionResult.Projected -> projected.projection.identity == bound.declared.callable
        is IntellijCompilerProjectionResult.LocalRejected,
        IntellijCompilerProjectionResult.Unsupported -> false
    }

/** A query ignores a rule whose function it cannot ground, so the check reads that rule as unproven. */
private fun KaSession.formal(
    target: CallbackTargetRead,
    function: KtNamedFunction,
    symbol: KaNamedFunctionSymbol,
    bound: CallbackEffectRuleBinding.Bound,
): RuleFormal? {
    val parameter = symbol.valueParameters.getOrNull(bound.declared.position.value) ?: return null
    if (supplyTarget(target, symbol, function) == null) return null
    if (!takesLambda(parameter))
        return RuleFormal.Decided(unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.NOT_A_FUNCTION_PARAMETER))
    if (inlinesCallback(symbol, parameter))
        return RuleFormal.Decided(EffectRuleCheck.AlreadyAnswered(InPlaceProofKind.INLINE_PARAMETER))
    return when (bound.origin) {
        CallbackEffectRuleOrigin.WORKSPACE -> RuleFormal.Workspace
        CallbackEffectRuleOrigin.LIBRARY -> libraryFormal(symbol, parameter)
    }
}

/** A library rule takes the dependency binding that a query reads for the same parameter. */
private fun KaSession.libraryFormal(
    symbol: KaNamedFunctionSymbol,
    parameter: KaValueParameterSymbol,
): RuleFormal =
    when (val candidate = dependencyCandidate(symbol, parameter)) {
        is Refinement.Rejected -> RuleFormal.Library(DeclaredCallbackEffectEvidence.Unavailable(candidate.failure))
        is Refinement.Refined ->
            when (val value = candidate.value) {
                is NativeDependencyCandidate.CallsInPlace ->
                    when (value.provenance) {
                        CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER ->
                            RuleFormal.Decided(EffectRuleCheck.AlreadyAnswered(InPlaceProofKind.INLINE_PARAMETER))
                        CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                        CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT,
                        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
                        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH ->
                            RuleFormal.Library(DeclaredCallbackEffectEvidence.BinaryContract(value.kind))
                    }
                is NativeDependencyCandidate.Iteration,
                NativeDependencyCandidate.LazyInitializer ->
                    RuleFormal.Decided(unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.REVIEWED_MODEL))
            }
    }

/**
 * Scans the workspace function's body for its formal parameter, in a scope whose subject is that function, with the
 * budget of a query. A scan that reaches a limit keeps the limit as its cause, so the rule is unproven.
 */
private fun CallbackEffectRuleCheckRead.workspaceEvidence(
    project: Project,
    function: KtNamedFunction,
    bound: CallbackEffectRuleBinding.Bound,
): Refinement<DeclaredCallbackEffectEvidence, DeclaredEffectsCheckRuleNotAppliedReasonDocument> {
    if (function.bodyExpression == null)
        return Refinement.Refined(
            DeclaredCallbackEffectEvidence.Unavailable(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN)
        )
    val parameter =
        function.valueParameters.getOrNull(bound.declared.position.value)
            ?: return Refinement.Rejected(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    // A query reads the lambda of a function that returns a function as an immutable value, which no rule closes.
    if (returnsCallable(function, observation)) return Refinement.Refined(DeclaredCallbackEffectEvidence.Failed)
    val (context, subject) =
        when (val prepared = scanContext(project, function)) {
            is Refinement.Refined -> prepared.value
            is Refinement.Rejected -> return prepared
        }
    val root = FormalCallbackScanRoot(function, parameter, subject)
    val formal =
        when (val identity = context.formalIdentity(root)) {
            is Refinement.Refined -> identity.value
            is Refinement.Rejected ->
                return Refinement.Refined(DeclaredCallbackEffectEvidence.Unavailable(identity.failure))
        }
    return Refinement.Refined(
        when (
            val scanned =
                IntellijCallbackFlowScan(context, root, CallbackParameterSummaries(budget, observation)).read(formal)
        ) {
            is Refinement.Refined ->
                DeclaredCallbackEffectEvidence.Scanned(
                    scanned.value.invocations.isNotEmpty(),
                    scanned.value.obligations,
                    scanned.value.scan,
                )
            is Refinement.Rejected -> DeclaredCallbackEffectEvidence.Failed
        }
    )
}

/**
 * The callback context of a query whose subject is [function]: its endpoint, compiled scope, and one shared work and
 * time allowance. A function the compiler cannot ground or scope is ungrounded.
 */
private fun CallbackEffectRuleCheckRead.scanContext(
    project: Project,
    function: KtNamedFunction,
): Refinement<Pair<IntellijCallbackFlowContext, RelationEndpoint>, DeclaredEffectsCheckRuleNotAppliedReasonDocument> {
    val ungrounded = Refinement.Rejected(DeclaredEffectsCheckRuleNotAppliedReasonDocument.TARGET_UNGROUNDED)
    val projection =
        IntellijK2RelationProjection(
            project,
            authority.workspaceRoot,
            limits,
            observation,
            budget.resources.workAllowance,
        )
    val grounded =
        when (val projected = projection.project(function)) {
            is IntellijRelationDeclarationProjection.Projected -> projected.evidence
            IntellijRelationDeclarationProjection.Unsupported -> return ungrounded
        }
    val subject =
        when (val resolved = RelationEndpoint.resolve(authority, RULE_SCOPE, grounded)) {
            is Refinement.Refined -> resolved.value
            is Refinement.Rejected -> return ungrounded
        }
    val request = RelationRequest.start(subject, RelationMeaning.Callers, budget)
    val scope =
        when (
            val compiled =
                IntellijRelationScopeCompiler()
                    .compile(
                        project = project,
                        request = request,
                        modelCompilation = WorkspaceSearchScopeModelCompilation.Compiled(model),
                        observation = observation,
                    )
        ) {
            is IntellijRelationScopeCompilation.Compiled -> compiled.scope
            is IntellijRelationScopeCompilation.Rejected -> return ungrounded
        }
    val allowance = IntellijRelationAllowance(System::nanoTime)
    val context =
        IntellijCallbackFlowContext(
            scope = scope,
            projection = projection,
            admitWork = { allowance.admitCallbackWork(budget.resources) },
            observation = observation,
            callbackExpiry = {
                if (allowance.elapsedLimitReached(budget.resources)) CallbackExpiryAdmission.EXPIRED
                else CallbackExpiryAdmission.CURRENT
            },
        )
    return Refinement.Refined(context to subject)
}

private fun unproven(reason: DeclaredEffectsCheckRuleNotAppliedReasonDocument) = EffectRuleCheck.Unproven(reason)

/** The authored and generated workspace sources a query reads; a bound host never admits library scope. */
private val RULE_SCOPE =
    SymbolSearchScope.Workspace(
        SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
        SymbolGeneratedSourcePolicy.INCLUDE,
        SymbolLibraryPolicy.EXCLUDE,
    )
