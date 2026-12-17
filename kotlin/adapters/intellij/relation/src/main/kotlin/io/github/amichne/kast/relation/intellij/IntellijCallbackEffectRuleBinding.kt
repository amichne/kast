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
import io.github.amichne.kast.protocol.contract.AdmittedDeclaredEffectSet
import io.github.amichne.kast.protocol.contract.AdmittedDeclaredEffectSets
import io.github.amichne.kast.protocol.contract.CallbackEffectDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetLoad
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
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

/** How one rule bound on the current read; `kast declared-effects check` reports this without running a query. */
sealed interface CallbackEffectRuleBinding {
    val rule: QueryCallbackEffectRuleReferenceDocument

    data class Bound(
        override val rule: QueryCallbackEffectRuleReferenceDocument,
        val declared: DeclaredCallbackEffectRule,
        val origin: CallbackEffectRuleOrigin,
    ) : CallbackEffectRuleBinding

    data class Rejected(
        override val rule: QueryCallbackEffectRuleReferenceDocument,
        val failure: QueryDeclaredEffectSetFailureDocument,
    ) : CallbackEffectRuleBinding
}

enum class CallbackEffectRuleOrigin {
    WORKSPACE,
    LIBRARY,
}

/**
 * Binds every rule of the admitted sets through K2: owner, name, and erased parameter types select exactly one Kotlin
 * function or compiled Java method. The first unbound rule rejects the whole selection, so a query never runs with part
 * of a set.
 */
object IntellijCallbackEffectRuleBinder {
    suspend fun bind(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        sets: AdmittedDeclaredEffectSets,
    ): Refinement<DeclaredCallbackEffects, QueryDeclaredEffectSetFailureDocument> {
        val bindings =
            when (val read = inspect(project, workspaceRoot, sets.sets) { rules -> rules.map { it.binding } }) {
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
                    QueryDeclaredEffectSetFailureDocument.RuleTargetDuplicate(
                        bound.first { it.declared.identity == effects.failure.first }.rule,
                        bound.first { it.declared.identity == effects.failure.second }.rule,
                    )
                )
        }
    }

    /**
     * Lists every declared set with each rule's binding on the current read, as `kast declared-effects check` reports
     * it, and reads each bound rule's parameter once to report what a `--declared-effects` query does with it.
     * Declared effect sets that failed to load are listed with their failure, and no rule of theirs is bound.
     */
    suspend fun check(
        project: Project,
        read: CallbackEffectRuleCheckRead,
        loads: List<DeclaredEffectSetLoad>,
    ): DeclaredEffectSetCheck {
        val admitted = loads.filterIsInstance<DeclaredEffectSetLoad.Admitted>().map { it.set }
        if (admitted.isEmpty()) return declaredEffectSetCheck(loads, emptyList(), emptyMap())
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
                is Refinement.Rejected -> return DeclaredEffectSetCheck.Unavailable(inspected.failure)
            }
        return declaredEffectSetCheck(loads, bindings, verdicts)
    }

    /**
     * Every rule's binding in set and rule order, given to [finish] inside the same read action, or the reason the
     * compiler could not be read at all.
     */
    private suspend fun <Result> inspect(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        sets: List<AdmittedDeclaredEffectSet>,
        finish: (List<InspectedRule>) -> Result,
    ): Refinement<Result, QueryDeclaredEffectSetFailureDocument> =
        try {
            if (project.isDisposed || DumbService.isDumb(project))
                Refinement.Rejected(QueryDeclaredEffectSetFailureDocument.RuleBindingUnavailable)
            else
                readAction {
                    Refinement.Refined(
                        finish(
                            sets.flatMap { set ->
                                set.document.rules.values.map {
                                    bindRule(RuleBindingRead(project, workspaceRoot), set, it)
                                }
                            }
                        )
                    )
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IndexNotReadyException) {
            Refinement.Rejected(QueryDeclaredEffectSetFailureDocument.RuleBindingUnavailable)
        }

    private fun bindRule(
        read: RuleBindingRead,
        set: AdmittedDeclaredEffectSet,
        rule: CallbackEffectRuleDocument,
    ): InspectedRule {
        val reference =
            QueryCallbackEffectRuleReferenceDocument(set.id, set.document.set.version, set.digest, rule.id)
        fun rejected(failure: QueryDeclaredEffectSetFailureDocument) =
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
            return rejected(QueryDeclaredEffectSetFailureDocument.RuleParameterOutOfRange(reference))
        val position =
            when (val parsed = ValueArgumentPosition.parse(rule.parameter.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected ->
                    return rejected(QueryDeclaredEffectSetFailureDocument.RuleParameterOutOfRange(reference))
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
    ): Refinement<DeclaredCallbackEffect, QueryDeclaredEffectSetFailureDocument> =
        when (effect) {
            is CallbackEffectDocument.InPlace -> Refinement.Refined(effect.invocation.admittedInPlace())
            is CallbackEffectDocument.InvokedBy ->
                when (val name = SymbolDiscoveryCandidateName.parse(effect.member.name.value)) {
                    is Refinement.Rejected ->
                        Refinement.Rejected(QueryDeclaredEffectSetFailureDocument.RuleUnresolved(reference))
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

    /** Methods of compiled Java classes named [owner]; `false` when the search stopped before it saw them all. */
    private fun javaMembers(read: RuleBindingRead, owner: String, name: String, search: RuleCandidateSearch): Boolean =
        javaClasses(read.project, owner, ProjectScope.getAllScope(read.project)).all { type ->
            analyze(type.kaModule(null)) {
                javaMethods(type, Name.identifier(name)).all { member ->
                    // A Java method never declares an extension receiver.
                    search.inspect(RuleCandidateShape(member.valueParameters.size, extension = false)) {
                        boundCallable(read, member, search.signature)
                    }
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
    ): Refinement<BoundCallable, QueryDeclaredEffectSetFailureDocument> {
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
                        val shape = RuleCandidateShape(member.valueParameters.size, member.receiverParameter != null)
                        search.inspect(shape) { boundCallable(read, member, search.signature) }
                    }
            }
        }
        if (!membersComplete || !javaMembers(read, owner, name, search))
            return search.finish(reference, exhausted = false)

        val functions =
            RuleFunctionCandidates.topLevel(
                project = read.project,
                fqName = "$owner.$name",
                shape = search.signature.shape,
                capacity = search.remaining,
            )
        val refined =
            functions.declarations.all { declaration ->
                search.inspect(RuleCandidateShape.of(declaration)) {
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

/** One rule's binding and, when it bound, its live declaration; neither leaves the binder's read action. */
private class InspectedRule(val binding: CallbackEffectRuleBinding, val function: RuleCallable?)

/** The project the rules are bound in and the workspace root that separates workspace from library declarations. */
private class RuleBindingRead(val project: Project, val workspaceRoot: CanonicalWorkspaceRoot)
