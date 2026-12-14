@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.ProjectScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPack
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPacks
import io.github.amichne.kast.protocol.contract.CallbackEffectDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackLoad
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateName
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import kotlinx.coroutines.CancellationException
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction

/** How one rule bound on the current read; `kast packs check` reports this without running a query. */
sealed interface CallbackEffectRuleBinding {
    val rule: QueryCallbackEffectRuleReferenceDocument

    data class Bound(
        override val rule: QueryCallbackEffectRuleReferenceDocument,
        val declared: DeclaredCallbackEffectRule,
        val origin: CallbackEffectRuleOrigin,
    ) : CallbackEffectRuleBinding

    data class Rejected(
        override val rule: QueryCallbackEffectRuleReferenceDocument,
        val failure: QueryCallbackEffectPackFailureDocument,
    ) : CallbackEffectRuleBinding
}

enum class CallbackEffectRuleOrigin {
    WORKSPACE,
    LIBRARY,
}

/**
 * Binds every rule of the admitted packs through K2: owner, name, and erased parameter types select exactly one Kotlin
 * function or compiled Java method. The first unbound rule rejects the whole selection, so a query never runs with part
 * of a pack.
 */
object IntellijCallbackEffectRuleBinder {
    suspend fun bind(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        packs: AdmittedCallbackEffectPacks,
    ): Refinement<DeclaredCallbackEffects, QueryCallbackEffectPackFailureDocument> {
        val bindings =
            when (val read = inspect(project, workspaceRoot, packs.packs) { rules -> rules.map { it.binding } }) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        val bound = bindings.map { binding ->
            when (binding) {
                is CallbackEffectRuleBinding.Bound -> binding
                is CallbackEffectRuleBinding.Rejected -> return Refinement.Rejected(binding.failure)
            }
        }
        return when (val effects = DeclaredCallbackEffects.of(bound.map { it.declared })) {
            is Refinement.Refined -> effects
            is Refinement.Rejected ->
                Refinement.Rejected(
                    QueryCallbackEffectPackFailureDocument.RuleTargetDuplicate(
                        bound.first { it.declared.identity == effects.failure.first }.rule,
                        bound.first { it.declared.identity == effects.failure.second }.rule,
                    )
                )
        }
    }

    /**
     * Lists every declared pack with each rule's binding on the current read, as `kast packs check` reports it, and
     * reads each bound rule's parameter once to report what a `--packs` query does with it. Packs that failed to load
     * are listed with their failure, and no rule of theirs is bound.
     */
    suspend fun check(
        project: Project,
        read: CallbackEffectRuleCheckRead,
        loads: List<CallbackEffectPackLoad>,
    ): CallbackEffectPackCheck {
        val admitted = loads.filterIsInstance<CallbackEffectPackLoad.Admitted>().map { it.pack }
        if (admitted.isEmpty()) return callbackEffectPackCheck(loads, emptyList(), emptyMap())
        val (bindings, verdicts) =
            when (
                val inspected =
                    inspect(project, read.authority.workspaceRoot, admitted) { rules ->
                        rules.map { it.binding } to
                            rules
                                .mapNotNull { rule ->
                                    (rule.binding as? CallbackEffectRuleBinding.Bound)?.let { bound ->
                                        bound.declared.identity to read.ruleVerdict(project, rule.function, bound)
                                    }
                                }
                                .toMap()
                    }
            ) {
                is Refinement.Refined -> inspected.value
                is Refinement.Rejected -> return CallbackEffectPackCheck.Unavailable(inspected.failure)
            }
        return callbackEffectPackCheck(loads, bindings, verdicts)
    }

    /**
     * Every rule's binding in pack and rule order, given to [finish] inside the same read action, or the reason the
     * compiler could not be read at all.
     */
    private suspend fun <Result> inspect(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        packs: List<AdmittedCallbackEffectPack>,
        finish: (List<InspectedRule>) -> Result,
    ): Refinement<Result, QueryCallbackEffectPackFailureDocument> =
        try {
            if (project.isDisposed || DumbService.isDumb(project))
                Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleBindingUnavailable)
            else
                readAction {
                    Refinement.Refined(
                        finish(
                            packs.flatMap { pack ->
                                pack.document.callbacks.values.map {
                                    bindRule(RuleBindingRead(project, workspaceRoot), pack, it)
                                }
                            }
                        )
                    )
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IndexNotReadyException) {
            Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleBindingUnavailable)
        }

    private fun bindRule(
        read: RuleBindingRead,
        pack: AdmittedCallbackEffectPack,
        rule: CallbackEffectRuleDocument,
    ): InspectedRule {
        val reference =
            QueryCallbackEffectRuleReferenceDocument(pack.id, pack.document.pack.version, pack.digest, rule.id)
        fun rejected(failure: QueryCallbackEffectPackFailureDocument) =
            InspectedRule(CallbackEffectRuleBinding.Rejected(reference, failure), null)
        val owner = rule.callable.owner.value
        val match =
            when (
                val bound =
                    uniqueCallable(
                        read,
                        reference,
                        owner,
                        rule.callable.name.value,
                        RuleSignature(rule.callable.parameters.values.map { it.value }, rule.callable.receiver?.value),
                    )
            ) {
                is Refinement.Refined -> bound.value
                is Refinement.Rejected -> return rejected(bound.failure)
            }
        if (rule.parameter.value >= match.signature.valueParameters.size)
            return rejected(QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange(reference))
        val position =
            when (val parsed = ValueArgumentPosition.parse(rule.parameter.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected ->
                    return rejected(QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange(reference))
            }
        val effect =
            when (val declared = declaredEffect(read, reference, owner, rule.effect)) {
                is Refinement.Refined -> declared.value
                is Refinement.Rejected -> return rejected(declared.failure)
            }
        return InspectedRule(
            CallbackEffectRuleBinding.Bound(
                reference,
                DeclaredCallbackEffectRule(reference.admittedRuleIdentity(), match.key.compiler, position, effect),
                match.key.origin,
            ),
            match.declaration,
        )
    }

    /** An `INVOKED_BY` rule's member must bind on the rule's owner exactly as the rule's own callable does. */
    private fun declaredEffect(
        read: RuleBindingRead,
        reference: QueryCallbackEffectRuleReferenceDocument,
        owner: String,
        effect: CallbackEffectDocument,
    ): Refinement<DeclaredCallbackEffect, QueryCallbackEffectPackFailureDocument> =
        when (effect) {
            is CallbackEffectDocument.InPlace -> Refinement.Refined(effect.invocation.admittedInPlace())
            is CallbackEffectDocument.InvokedBy ->
                when (val name = SymbolDiscoveryCandidateName.parse(effect.member.name.value)) {
                    is Refinement.Rejected ->
                        Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleUnresolved(reference))
                    is Refinement.Refined ->
                        when (
                            val member =
                                uniqueCallable(
                                    read,
                                    reference,
                                    owner,
                                    effect.member.name.value,
                                    RuleSignature(effect.member.parameters.values.map { it.value }, receiver = null),
                                )
                        ) {
                            is Refinement.Refined ->
                                Refinement.Refined(DeclaredCallbackEffect.InvokedBy(member.value.signature, name.value))
                            is Refinement.Rejected -> member
                        }
                }
        }

    /** A second declaration proves ambiguity even if a candidate limit prevents exhausting the search. */
    private fun uniqueCallable(
        read: RuleBindingRead,
        reference: QueryCallbackEffectRuleReferenceDocument,
        owner: String,
        name: String,
        signature: RuleSignature,
    ): Refinement<BoundCallable, QueryCallbackEffectPackFailureDocument> {
        val scope = ProjectScope.getAllScope(read.project)
        val search = RuleCandidateSearch(signature)
        val classes = mutableListOf<KtClassOrObject>()
        val ownersComplete =
            KotlinFullClassNameIndex.processElements(owner, read.project, scope) { declaration ->
                ProgressManager.checkCanceled()
                classes.size < RuleFunctionCandidates.LIMIT && classes.add(declaration)
            }
        val membersComplete = classes.all { declaration ->
            analyze(declaration) {
                declaration.classSymbol
                    ?.declaredMemberScope
                    ?.callables(Name.identifier(name))
                    ?.filterIsInstance<KaNamedFunctionSymbol>()
                    .orEmpty()
                    .all { member ->
                        search.inspect(member.valueParameters.size) { boundCallable(read, member, search.signature) }
                    }
            }
        }
        if (!membersComplete) return search.finish(reference, exhausted = false)
        val javaComplete =
            javaClasses(read.project, owner, scope).all { type ->
                analyze(type.kaModule(null)) {
                    javaMethods(type, Name.identifier(name)).all { member ->
                        search.inspect(member.valueParameters.size) { boundCallable(read, member, search.signature) }
                    }
                }
            }
        if (!javaComplete) return search.finish(reference, exhausted = false)

        val functions =
            RuleFunctionCandidates.topLevel(
                project = read.project,
                fqName = "$owner.$name",
                arity = search.signature.parameters.size,
                capacity = search.remaining,
            )
        val refined =
            functions.declarations.all { declaration ->
                search.inspect(declaration.valueParameters.size) {
                    analyze(declaration) {
                        (declaration.symbol as? KaNamedFunctionSymbol)?.let {
                            boundCallable(read, it, search.signature)
                        }
                    }
                }
            }
        return search.finish(
            reference,
            ownersComplete && functions.termination == ProviderTermination.TERMINAL && refined,
        )
    }

    /**
     * The workspace root decides between workspace and library, as it does for the rule's use in the basis: K2 reports
     * a decompiled declaration, and a library declaration read from attached sources, as source. K2 reads a compiled
     * Java method as Java source too, so a Java method binds only from a library file: no Kotlin body can prove its
     * rule. Synthesized origins cannot carry a rule.
     */
    private fun KaNamedFunctionSymbol.ruleKey(
        compiler: CompilerSymbolIdentity,
        workspaceRoot: CanonicalWorkspaceRoot,
    ): RuleDeclarationKey? =
        when (origin) {
            KaSymbolOrigin.SOURCE,
            KaSymbolOrigin.LIBRARY -> psi?.let { ruleDeclarationKey(compiler, it, workspaceRoot) }
            KaSymbolOrigin.JAVA_SOURCE,
            KaSymbolOrigin.JAVA_LIBRARY ->
                psi?.let { ruleDeclarationKey(compiler, it, workspaceRoot) as? RuleDeclarationKey.Library }
            KaSymbolOrigin.SOURCE_MEMBER_GENERATED,
            KaSymbolOrigin.SAM_CONSTRUCTOR,
            KaSymbolOrigin.TYPEALIASED_CONSTRUCTOR,
            KaSymbolOrigin.INTERSECTION_OVERRIDE,
            KaSymbolOrigin.SUBSTITUTION_OVERRIDE,
            KaSymbolOrigin.DELEGATED,
            KaSymbolOrigin.JAVA_SYNTHETIC_PROPERTY,
            KaSymbolOrigin.PROPERTY_BACKING_FIELD,
            KaSymbolOrigin.PLUGIN,
            KaSymbolOrigin.JS_DYNAMIC,
            KaSymbolOrigin.NATIVE_FORWARD_DECLARATION -> null
        }

    /**
     * A function matches when its erased value-parameter types equal the rule's, in order, and its erased extension
     * receiver equals the rule's receiver. A rule without a receiver matches only a function without one.
     */
    private fun KaSession.boundCallable(
        read: RuleBindingRead,
        function: KaNamedFunctionSymbol,
        signature: RuleSignature,
    ): BoundCallable? {
        val erased = function.valueParameters.map { erasedName(it.returnType) ?: return null }
        if (erased != signature.parameters) return null
        val receiver = function.receiverParameter?.let { erasedName(it.returnType) ?: return null }
        if (receiver != signature.receiver) return null
        val projection =
            when (val projected = function.compilerProjection(this)) {
                is IntellijCompilerProjectionResult.Projected -> projected.projection
                is IntellijCompilerProjectionResult.LocalRejected,
                IntellijCompilerProjectionResult.Unsupported -> return null
            }
        val key = function.ruleKey(projection.identity, read.workspaceRoot) ?: return null
        return BoundCallable(
            key,
            projection.signature as? CanonicalCompilerSignature.Function ?: return null,
            when (val declaration = function.psi) {
                is KtNamedFunction -> RuleCallable.Kotlin(declaration)
                is PsiMethod -> RuleCallable.Java(declaration)
                else -> null
            },
        )
    }

    /**
     * A class type erases to its qualified name, so `() -> T` is `kotlin.Function0`; a type parameter keeps its name. A
     * Java type erases as its lower bound, the name Kotlin reads: `java.lang.String` is `kotlin.String`.
     */
    private fun erasedName(type: KaType): String? =
        when (type) {
            is KaClassType -> type.classId.asSingleFqName().asString()
            is KaTypeParameterType -> type.name.asString()
            is KaFlexibleType -> erasedName(type.lowerBound)
            else -> null
        }
}

/** The erased value-parameter classifiers a rule names, and its extension receiver's classifier when it has one. */
private data class RuleSignature(val parameters: List<String>, val receiver: String?)

/** Member and top-level declarations share one bounded search. Only K2 can establish a match. */
private class RuleCandidateSearch(val signature: RuleSignature) {
    private val matches = mutableMapOf<RuleDeclarationKey, BoundCallable>()
    var remaining = RuleFunctionCandidates.LIMIT
        private set

    fun inspect(arity: Int, candidate: () -> BoundCallable?): Boolean {
        ProgressManager.checkCanceled()
        if (arity != signature.parameters.size) return true
        // Overflow can refute a singleton. It can never prove uniqueness or absence.
        if (remaining > 0 || matches.size == 1) candidate()?.let { matches.putIfAbsent(it.key, it) }
        if (remaining == 0) return false
        remaining--
        return matches.size < 2
    }

    fun finish(
        reference: QueryCallbackEffectRuleReferenceDocument,
        exhausted: Boolean,
    ): Refinement<BoundCallable, QueryCallbackEffectPackFailureDocument> =
        when {
            matches.size > 1 -> Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleAmbiguous(reference))
            !exhausted -> Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleCandidateLimit(reference))
            matches.isEmpty() -> Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleUnresolved(reference))
            else -> Refinement.Refined(matches.values.single())
        }
}

/** [declaration] is live PSI and stays inside the binder's read action. */
private data class BoundCallable(
    val key: RuleDeclarationKey,
    val signature: CanonicalCompilerSignature.Function,
    val declaration: RuleCallable?,
)

/** The live declaration a rule bound, which `kast packs check` reads inside the binder's read action. */
internal sealed interface RuleCallable {
    data class Kotlin(val function: KtNamedFunction) : RuleCallable

    data class Java(val method: PsiMethod) : RuleCallable
}

/** One rule's binding and, when it bound, its live declaration; neither leaves the binder's read action. */
private class InspectedRule(val binding: CallbackEffectRuleBinding, val function: RuleCallable?)

/** The project the rules are bound in and the workspace root that separates workspace from library declarations. */
private class RuleBindingRead(val project: Project, val workspaceRoot: CanonicalWorkspaceRoot)
