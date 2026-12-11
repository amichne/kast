package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.ProjectScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPack
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPacks
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectInvocationDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackLoad
import io.github.amichne.kast.protocol.contract.CallbackEffectQualifiedNameDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackDigest
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackVersion
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateName
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import kotlinx.coroutines.CancellationException
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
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
 * function. The first unbound rule rejects the whole selection, so a query never runs with part of a pack.
 */
object IntellijCallbackEffectRuleBinder {
    suspend fun bind(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        packs: AdmittedCallbackEffectPacks,
    ): Refinement<DeclaredCallbackEffects, QueryCallbackEffectPackFailureDocument> {
        val bindings =
            when (val read = inspect(project, workspaceRoot, packs.packs)) {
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
     * Lists every declared pack with each rule's binding on the current read, as `kast packs check` reports it. Packs
     * that failed to load are listed with their failure, and no rule of theirs is bound.
     */
    suspend fun check(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        loads: List<CallbackEffectPackLoad>,
    ): CallbackEffectPackCheck {
        val admitted = loads.filterIsInstance<CallbackEffectPackLoad.Admitted>().map { it.pack }
        val bindings =
            if (admitted.isEmpty()) emptyList()
            else
                when (val read = inspect(project, workspaceRoot, admitted)) {
                    is Refinement.Refined -> read.value
                    is Refinement.Rejected -> return CallbackEffectPackCheck.Unavailable(read.failure)
                }
        return callbackEffectPackCheck(loads, bindings)
    }

    /** Every rule's binding in pack and rule order, or the reason the compiler could not be read at all. */
    private suspend fun inspect(
        project: Project,
        workspaceRoot: CanonicalWorkspaceRoot,
        packs: List<AdmittedCallbackEffectPack>,
    ): Refinement<List<CallbackEffectRuleBinding>, QueryCallbackEffectPackFailureDocument> =
        try {
            if (project.isDisposed || DumbService.isDumb(project))
                Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleBindingUnavailable)
            else
                readAction {
                    Refinement.Refined(
                        packs.flatMap { pack ->
                            pack.document.callbacks.values.map {
                                bindRule(RuleBindingRead(project, workspaceRoot), pack, it)
                            }
                        }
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
    ): CallbackEffectRuleBinding {
        val reference =
            QueryCallbackEffectRuleReferenceDocument(pack.id, pack.document.pack.version, pack.digest, rule.id)
        fun rejected(failure: QueryCallbackEffectPackFailureDocument) =
            CallbackEffectRuleBinding.Rejected(reference, failure)
        val owner = rule.callable.owner.value
        val match =
            when (
                val bound = uniqueCallable(read, reference, owner, rule.callable.name.value, rule.callable.parameters)
            ) {
                is Refinement.Refined -> bound.value
                is Refinement.Rejected -> return rejected(bound.failure)
            }
        if (rule.parameter.value >= match.parameterCount)
            return rejected(QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange(reference))
        val position =
            when (val parsed = ValueArgumentPosition.parse(rule.parameter.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected ->
                    return rejected(QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange(reference))
            }
        val effect =
            when (val declared = rule.effect) {
                is CallbackEffectDocument.InPlace -> declared.invocation.declared()
                is CallbackEffectDocument.InvokedBy -> {
                    val name =
                        when (val parsed = SymbolDiscoveryCandidateName.parse(declared.member.name.value)) {
                            is Refinement.Refined -> parsed.value
                            is Refinement.Rejected ->
                                return rejected(QueryCallbackEffectPackFailureDocument.RuleUnresolved(reference))
                        }
                    when (
                        val member =
                            uniqueCallable(
                                read,
                                reference,
                                owner,
                                declared.member.name.value,
                                declared.member.parameters,
                            )
                    ) {
                        is Refinement.Refined -> DeclaredCallbackEffect.InvokedBy(member.value.identity, name)
                        is Refinement.Rejected -> return rejected(member.failure)
                    }
                }
            }
        return CallbackEffectRuleBinding.Bound(
            reference,
            DeclaredCallbackEffectRule(reference.declaredIdentity(), match.identity, position, effect),
            match.origin,
        )
    }

    /** Exactly one declaration must match; none is unresolved and several are ambiguous. */
    private fun uniqueCallable(
        read: RuleBindingRead,
        reference: QueryCallbackEffectRuleReferenceDocument,
        owner: String,
        name: String,
        parameters: BoundedProtocolList<CallbackEffectQualifiedNameDocument>,
    ): Refinement<BoundCallable, QueryCallbackEffectPackFailureDocument> {
        val matches = candidates(read, owner, name, parameters.values.map { it.value }).distinctBy { it.identity }
        return when (matches.size) {
            0 -> Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleUnresolved(reference))
            1 -> Refinement.Refined(matches.single())
            else -> Refinement.Rejected(QueryCallbackEffectPackFailureDocument.RuleAmbiguous(reference))
        }
    }

    /** Member functions of the named class or object, and top-level functions when the owner names a package. */
    private fun candidates(
        read: RuleBindingRead,
        owner: String,
        name: String,
        parameters: List<String>,
    ): List<BoundCallable> {
        val scope = ProjectScope.getAllScope(read.project)
        val classes = mutableListOf<KtClassOrObject>()
        KotlinFullClassNameIndex.processElements(owner, read.project, scope) {
            ProgressManager.checkCanceled()
            classes += it
            classes.size <= MAX_CANDIDATE_DECLARATIONS
        }
        val functions = mutableListOf<KtNamedFunction>()
        KotlinTopLevelFunctionFqnNameIndex.processElements("$owner.$name", read.project, scope) {
            ProgressManager.checkCanceled()
            functions += it
            functions.size <= MAX_CANDIDATE_DECLARATIONS
        }
        // Leave the index callbacks before invoking K2.
        val members = classes.flatMap { declaration ->
            analyze(declaration) {
                declaration.classSymbol
                    ?.declaredMemberScope
                    ?.callables(Name.identifier(name))
                    ?.filterIsInstance<KaNamedFunctionSymbol>()
                    ?.mapNotNull { boundCallable(read, it, parameters) }
                    ?.toList()
                    .orEmpty()
            }
        }
        val topLevel = functions.mapNotNull { declaration ->
            analyze(declaration) {
                (declaration.symbol as? KaNamedFunctionSymbol)?.let { boundCallable(read, it, parameters) }
            }
        }
        return members + topLevel
    }

    /**
     * The workspace root decides between workspace and library, as it does for the rule's use in the basis: K2 reports
     * a decompiled declaration, and a library declaration read from attached sources, as source. Java and synthesized
     * origins cannot carry a rule.
     */
    private fun KaNamedFunctionSymbol.ruleOrigin(workspaceRoot: CanonicalWorkspaceRoot): CallbackEffectRuleOrigin? =
        when (origin) {
            KaSymbolOrigin.SOURCE,
            KaSymbolOrigin.LIBRARY -> psi?.containingFile?.virtualFile?.let { ruleOrigin(it, workspaceRoot) }
            KaSymbolOrigin.SOURCE_MEMBER_GENERATED,
            KaSymbolOrigin.JAVA_SOURCE,
            KaSymbolOrigin.JAVA_LIBRARY,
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

    private fun ruleOrigin(file: VirtualFile, workspaceRoot: CanonicalWorkspaceRoot): CallbackEffectRuleOrigin? =
        when (val detached = detachRelationFile(file, workspaceRoot)) {
            is IntellijDetachedRelationFile.Found ->
                when (detached.identity) {
                    is SymbolDiscoveryFileIdentity.Workspace -> CallbackEffectRuleOrigin.WORKSPACE
                    is SymbolDiscoveryFileIdentity.External -> CallbackEffectRuleOrigin.LIBRARY
                }
            IntellijDetachedRelationFile.Unsupported -> null
        }

    /** A function matches when its erased value-parameter types equal the rule's, in order. */
    private fun KaSession.boundCallable(
        read: RuleBindingRead,
        function: KaNamedFunctionSymbol,
        parameters: List<String>,
    ): BoundCallable? {
        val erased = function.valueParameters.map { erasedName(it.returnType) ?: return null }
        if (erased != parameters) return null
        val projection =
            when (val projected = function.compilerProjection(this)) {
                is IntellijCompilerProjectionResult.Projected -> projected.projection
                is IntellijCompilerProjectionResult.LocalRejected,
                IntellijCompilerProjectionResult.Unsupported -> return null
            }
        val origin = function.ruleOrigin(read.workspaceRoot) ?: return null
        return BoundCallable(projection.identity, function.valueParameters.size, origin)
    }

    /**
     * A class type erases to its qualified name, so `() -> T` is `kotlin.Function0`; a type parameter keeps its name.
     */
    private fun erasedName(type: KaType): String? =
        when (type) {
            is KaClassType -> type.classId.asSingleFqName().asString()
            is KaTypeParameterType -> type.name.asString()
            else -> null
        }
}

/** Pack primitives were admitted by ingress with the same grammar, so a rejection here is a defect. */
private fun QueryCallbackEffectRuleReferenceDocument.declaredIdentity(): DeclaredCallbackEffectRuleIdentity =
    DeclaredCallbackEffectRuleIdentity(
        DeclaredCallbackEffectPackId.parse(pack.value).admittedOrDefect(),
        DeclaredCallbackEffectPackVersion.parse(version.value).admittedOrDefect(),
        DeclaredCallbackEffectPackDigest.parse(sha256.value).admittedOrDefect(),
        DeclaredCallbackEffectRuleId.parse(rule.value).admittedOrDefect(),
    )

private fun <Value> Refinement<Value, *>.admittedOrDefect(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("An admitted pack primitive was rejected: $failure")
    }

/** The pack grammar has no unbounded in-place count, so the in-place refinement cannot reject. */
private fun CallbackEffectInvocationDocument.declared(): DeclaredCallbackEffect.InPlace =
    DeclaredCallbackEffect.InPlace.of(
            when (this) {
                CallbackEffectInvocationDocument.EXACTLY_ONCE -> CallbackDependencyInvocationKind.EXACTLY_ONCE
                CallbackEffectInvocationDocument.AT_MOST_ONCE -> CallbackDependencyInvocationKind.AT_MOST_ONCE
                CallbackEffectInvocationDocument.AT_LEAST_ONCE -> CallbackDependencyInvocationKind.AT_LEAST_ONCE
                CallbackEffectInvocationDocument.UNKNOWN -> CallbackDependencyInvocationKind.UNKNOWN
            }
        )
        .admittedOrDefect()

private data class BoundCallable(
    val identity: CompilerSymbolIdentity,
    val parameterCount: Int,
    val origin: CallbackEffectRuleOrigin,
)

private const val MAX_CANDIDATE_DECLARATIONS = 64

/** The project the rules are bound in and the workspace root that separates workspace from library declarations. */
private class RuleBindingRead(val project: Project, val workspaceRoot: CanonicalWorkspaceRoot)
