@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.change.intellij.replacement

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.change.contract.replacement.BoundCallReplacement
import io.github.amichne.kast.change.contract.replacement.CallEligibility
import io.github.amichne.kast.change.contract.replacement.CallReplacementCompiler
import io.github.amichne.kast.change.contract.replacement.CallReplacementCompilerFailure
import io.github.amichne.kast.change.contract.replacement.CallableSignature
import io.github.amichne.kast.change.contract.replacement.EligibleCall
import io.github.amichne.kast.change.contract.replacement.ParameterPresence
import io.github.amichne.kast.change.contract.replacement.PassedValue
import io.github.amichne.kast.change.contract.replacement.PlannedReference
import io.github.amichne.kast.change.contract.replacement.RecipeSignatures
import io.github.amichne.kast.change.contract.replacement.ResidueDetail
import io.github.amichne.kast.change.contract.replacement.RewrittenSource
import io.github.amichne.kast.change.contract.replacement.SelectedDeclaration
import io.github.amichne.kast.change.contract.replacement.SelectedRecipe
import io.github.amichne.kast.change.contract.replacement.SignatureParameter
import io.github.amichne.kast.change.contract.replacement.SignatureReadFailure
import io.github.amichne.kast.change.contract.replacement.UnsupportedDeclarationShape
import io.github.amichne.kast.change.contract.replacement.eligibility
import io.github.amichne.kast.change.contract.replacement.settle
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.provenanceOf
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** Reads the declarations and the uses of a recipe, and compiles each changed file in memory. It writes no file. */
fun bindCallReplacementCompiler(project: Project, model: WorkspaceSearchScopeModel): CallReplacementCompiler =
    HostedCallReplacementCompiler(project, model)

private class HostedCallReplacementCompiler(
    private val project: Project,
    private val model: WorkspaceSearchScopeModel,
) : CallReplacementCompiler {
    override fun signatures(recipe: SelectedRecipe): Refinement<RecipeSignatures, SignatureReadFailure> =
        read(SignatureReadFailure::Unavailable) {
            val read = recipe.declarations().associateWith { signature(it) }
            val failure = read.values.filterIsInstance<Refinement.Rejected<SignatureReadFailure>>().firstOrNull()
            val signatures =
                read.values.filterIsInstance<Refinement.Refined<CallableSignature>>().associate {
                    it.value.declaration to it.value
                }
            failure
                ?: Refinement.Refined(
                    RecipeSignatures(
                        signatures.getValue(recipe.old.key),
                        signatures.getValue(recipe.new.key),
                        recipe.constructors.map { signatures.getValue(it.key) },
                    )
                )
        }

    /** One read action for each file, so a write or the end of the request waits for one file at most. */
    override suspend fun plan(
        replacement: BoundCallReplacement,
        recipe: SelectedRecipe,
        selection: Set<RelationOccurrence>,
        waived: Set<RelationOccurrence>,
    ): Refinement<List<PlannedReference>, CallReplacementCompilerFailure> {
        val planned = mutableListOf<PlannedReference>()
        for ((file, occurrences) in selection.groupBy { it.file }) {
            currentCoroutineContext().ensureActive()
            val planning = FilePlanning(replacement = replacement, recipe = recipe, identity = file, waived = waived)
            when (val read = read({ it }) { planning.plan(occurrences) }) {
                is Refinement.Refined -> planned += read.value
                is Refinement.Rejected -> return read
            }
        }
        return Refinement.Refined(planned)
    }

    private fun signature(declaration: SelectedDeclaration): Refinement<CallableSignature, SignatureReadFailure> =
        when (val function = declaration.function()) {
            is Refinement.Refined -> function.value.signature(declaration)
            is Refinement.Rejected -> function
        }

    private fun SelectedDeclaration.function(): Refinement<KtFunction, SignatureReadFailure> {
        val file = psiFile(selector.file)
        val function = (file as? KtFile)?.functionAt(selector.range)
        return when {
            function != null -> Refinement.Refined(function)
            file == null || file is KtFile ->
                Refinement.Rejected(SignatureReadFailure.Unavailable(CallReplacementCompilerFailure.SOURCE_CHANGED))
            else ->
                Refinement.Rejected(
                    SignatureReadFailure.Unsupported(key, UnsupportedDeclarationShape.NOT_KOTLIN_SOURCE)
                )
        }
    }

    private fun psiFile(file: SymbolDiscoveryFileIdentity): PsiFile? =
        when (file) {
            is SymbolDiscoveryFileIdentity.Workspace ->
                LocalFileSystem.getInstance().findFileByPath(file.path.value)?.let {
                    PsiManager.getInstance(project).findFile(it)
                }
            is SymbolDiscoveryFileIdentity.External -> null
        }

    /** The references of one file. Each instance belongs to one read action. */
    private inner class FilePlanning(
        private val replacement: BoundCallReplacement,
        private val recipe: SelectedRecipe,
        private val identity: SymbolDiscoveryFileIdentity,
        private val waived: Set<RelationOccurrence>,
    ) {
        fun plan(
            occurrences: List<RelationOccurrence>
        ): Refinement<List<PlannedReference>, CallReplacementCompilerFailure> {
            val file = psiFile(identity)
            val functions =
                recipe.declarations().mapNotNull { declaration ->
                    when (val function = declaration.function()) {
                        is Refinement.Refined -> declaration.key to function.value
                        is Refinement.Rejected -> null
                    }
                }
            val uses = occurrences.mapNotNull { occurrence ->
                when (val syntax = file?.useSyntax(occurrence.range)) {
                    is Refinement.Refined -> occurrence to syntax.value
                    is Refinement.Rejected,
                    null -> null
                }
            }
            return if (file == null || uses.size != occurrences.size || functions.size != recipe.declarations().size)
                Refinement.Rejected(CallReplacementCompilerFailure.SOURCE_CHANGED)
            else Refinement.Refined(plan(file, uses, functions.toMap()))
        }

        private fun plan(
            file: PsiFile,
            uses: List<Pair<RelationOccurrence, UseSyntax>>,
            functions: Map<DeclarationKey.Source, KtFunction>,
        ): List<PlannedReference> {
            val root = rootDetail(file)
            val decisions = uses.map { (occurrence, syntax) -> decide(occurrence, syntax, root, functions) }
            val open = decisions.filterIsInstance<UseDecision.Open>()
            val rewritten = if (file is KtFile && open.isNotEmpty()) rewrite(file, open, functions) else emptyList()
            return decisions.filterIsInstance<UseDecision.Decided>().map { it.reference } + rewritten
        }

        private fun decide(
            occurrence: RelationOccurrence,
            syntax: UseSyntax,
            root: ResidueDetail?,
            functions: Map<DeclarationKey.Source, KtFunction>,
        ): UseDecision =
            when (syntax) {
                is UseSyntax.NameOnly -> UseDecision.Decided(PlannedReference.NameOnly(occurrence, syntax.kind))
                is UseSyntax.Other -> stays(occurrence, syntax.expression, waiver(occurrence) ?: root ?: syntax.detail)
                is UseSyntax.Call -> {
                    val fixed =
                        waiver(occurrence)
                            ?: root
                            ?: ResidueDetail.INSIDE_REPLACEMENT.takeIf { functions.holdInReplacement(syntax.call) }
                    if (fixed == null) decide(occurrence, syntax, functions.getValue(recipe.old.key))
                    else stays(occurrence, syntax.expression, fixed)
                }
            }

        /** The first reason of a use, because the person who accepted the call decided it before the recipe. */
        private fun waiver(occurrence: RelationOccurrence): ResidueDetail? =
            ResidueDetail.RULE_WAIVER.takeIf { occurrence in waived }

        private fun decide(occurrence: RelationOccurrence, syntax: UseSyntax.Call, old: KtFunction): UseDecision {
            val use = analyze(syntax.call) { observe(syntax, old) }
            return when (val decision = use?.let { replacement.eligibility(it.call) }) {
                null -> stays(occurrence, syntax.expression, ResidueDetail.CALL_UNRESOLVED)
                is CallEligibility.Stays -> stays(occurrence, syntax.expression, decision.detail)
                is CallEligibility.Eligible ->
                    UseDecision.Open(
                        occurrence = occurrence,
                        expression = syntax.expression,
                        call = decision.call,
                        types = use.types,
                    )
            }
        }

        private fun stays(occurrence: RelationOccurrence, expression: PsiElement, detail: ResidueDetail) =
            UseDecision.Decided(PlannedReference.Stays(occurrence, expression.useText(), detail))

        /**
         * What the source root of the file says about each use in it. A build that adds the output of a task with
         * `srcDir` leaves the root authored in the model, because only the build script knows that a task writes it.
         */
        private fun rootDetail(file: PsiFile): ResidueDetail? =
            when (model.provenanceOf(identity)) {
                WorkspaceSourceRootProvenance.AUTHORED ->
                    ResidueDetail.GENERATED_SOURCE_ROOT.takeIf {
                        IntellijProjectSourceMembership.isInExcludedDirectory(project, file.virtualFile)
                    }
                WorkspaceSourceRootProvenance.GENERATED -> ResidueDetail.GENERATED_SOURCE_ROOT
                WorkspaceSourceRootProvenance.UNKNOWN -> ResidueDetail.SOURCE_ROOT_UNKNOWN
            }

        private fun Map<DeclarationKey.Source, KtFunction>.holdInReplacement(call: PsiElement): Boolean {
            val holders =
                listOf(getValue(recipe.new.key)) +
                    recipe.constructors.map { getValue(it.key).let { made -> made.containingClassOrObject ?: made } }
            return holders.any { PsiTreeUtil.isAncestor(it, call, false) }
        }

        private fun rewrite(
            file: KtFile,
            uses: List<UseDecision.Open>,
            functions: Map<DeclarationKey.Source, KtFunction>,
        ): List<PlannedReference> {
            val check =
                ReplacementFileCheck(
                    file = file,
                    replacement = replacement,
                    intended = intended(functions),
                    originalTypes = uses.flatMap { it.types.entries }.associate { it.key to it.value },
                )
            val settled = check.settle(uses.map { it.call })
            val source = RewrittenSource.compose(file.text, settled.verified.map { it.rewrite })
            val byCall = uses.associateBy { it.call }
            return settled.verified.map { attempt ->
                val use = byCall.getValue(attempt.call)
                PlannedReference.Changed(
                    use.occurrence,
                    use.expression.useText(),
                    source.rewrittenText(attempt.rewrite),
                )
            } +
                settled.failed.map { failed ->
                    val use = byCall.getValue(failed.call)
                    PlannedReference.Stays(use.occurrence, use.expression.useText(), failed.detail)
                }
        }

        private fun intended(functions: Map<DeclarationKey.Source, KtFunction>): IntendedBindings =
            IntendedBindings(
                functions.getValue(recipe.new.key).target(),
                replacement.arguments.mapIndexedNotNull { index, argument ->
                    when (val value = argument.value) {
                        is PassedValue.Hole -> null
                        is PassedValue.Construct ->
                            IntendedConstructor(index, functions.getValue(value.constructor).target())
                    }
                },
            )
    }

    private fun <Value, Failure> read(
        unavailable: (CallReplacementCompilerFailure) -> Failure,
        block: () -> Refinement<Value, Failure>,
    ): Refinement<Value, Failure> =
        try {
            if (project.isDisposed || DumbService.getInstance(project).isDumb)
                Refinement.Rejected(unavailable(CallReplacementCompilerFailure.PROJECT_UNAVAILABLE))
            else
                ReadAction.nonBlocking<Refinement<Value, Failure>> { block() }
                    .inSmartMode(project)
                    .executeSynchronously()
        } catch (cancellation: ProcessCanceledException) {
            throw cancellation
        } catch (_: Exception) {
            Refinement.Rejected(unavailable(CallReplacementCompilerFailure.COMPILER_UNAVAILABLE))
        }
}

private sealed interface UseDecision {
    data class Decided(val reference: PlannedReference) : UseDecision

    /** The call meets the recipe, and the compiler has not yet read its new text. */
    data class Open(
        val occurrence: RelationOccurrence,
        val expression: PsiElement,
        val call: EligibleCall,
        val types: Map<ExactDeclarationTextRange, ExpressionType>,
    ) : UseDecision
}

private fun SelectedRecipe.declarations(): List<SelectedDeclaration> = listOf(old, new) + constructors

private fun KtFile.functionAt(range: ExactDeclarationTextRange): KtFunction? =
    PsiTreeUtil.collectElementsOfType(this, KtFunction::class.java).singleOrNull {
        it.textRange.startOffset == range.startInclusive && it.textRange.endOffset == range.endExclusive
    }

private fun KtFunction.target(): BindingTarget =
    BindingText.Original(containingKtFile).source(this, this is KtConstructor<*>)

private fun KtFunction.signature(
    declaration: SelectedDeclaration
): Refinement<CallableSignature, SignatureReadFailure> {
    val parameters = valueParameters.mapNotNull { parameter ->
        parameter.name
            ?.let { parameterName(it) }
            ?.let { name ->
                SignatureParameter(
                    name,
                    if (parameter.hasDefaultValue()) ParameterPresence.OPTIONAL else ParameterPresence.REQUIRED,
                )
            }
    }
    val shape = unsupportedShape()
    return when {
        shape != null -> Refinement.Rejected(SignatureReadFailure.Unsupported(declaration.key, shape))
        parameters.size != valueParameters.size ->
            Refinement.Rejected(SignatureReadFailure.Unavailable(CallReplacementCompilerFailure.COMPILER_UNAVAILABLE))
        else -> Refinement.Refined(CallableSignature(declaration.key, parameters))
    }
}

private fun KtFunction.unsupportedShape(): UnsupportedDeclarationShape? {
    val owner = (this as? KtConstructor<*>)?.containingClassOrObject
    return when {
        this is KtNamedFunction && !isTopLevel -> UnsupportedDeclarationShape.NOT_TOP_LEVEL
        owner is KtClass && owner.isInner() -> UnsupportedDeclarationShape.INNER_CLASS
        receiverTypeReference != null -> UnsupportedDeclarationShape.EXTENSION
        contextReceivers.isNotEmpty() || modifierList?.contextParameterList != null ->
            UnsupportedDeclarationShape.CONTEXT_PARAMETERS
        valueParameters.any { it.isVarArg } -> UnsupportedDeclarationShape.VARIABLE_ARGUMENTS
        else -> null
    }
}
