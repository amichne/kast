@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.change.intellij.replacement

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.change.contract.replacement.AttemptObservation
import io.github.amichne.kast.change.contract.replacement.BoundCallReplacement
import io.github.amichne.kast.change.contract.replacement.CounterpartOffset
import io.github.amichne.kast.change.contract.replacement.NameBinding
import io.github.amichne.kast.change.contract.replacement.PassedValue
import io.github.amichne.kast.change.contract.replacement.ReplacementAttempt
import io.github.amichne.kast.change.contract.replacement.ReplacementCheck
import io.github.amichne.kast.change.contract.replacement.ResidueDetail
import io.github.amichne.kast.change.contract.replacement.RewrittenSource
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.projectStructure.KaDanglingFileResolutionMode
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.session.analyzeCopy
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportList
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtReferenceExpression

/** The declarations that the names of a new call must select. [constructors] has the order of the arguments. */
internal data class IntendedBindings(val function: BindingTarget, val constructors: List<IntendedConstructor>)

/** [argument] is the place of the constructor call among the arguments of the new call. */
internal data class IntendedConstructor(val argument: Int, val target: BindingTarget)

/**
 * Compares the compiler facts of [file] with the facts of the same file with a set of changes. The changed text exists
 * only in memory. Use one instance inside one read action.
 */
internal class ReplacementFileCheck(
    private val file: KtFile,
    private val replacement: BoundCallReplacement,
    private val intended: IntendedBindings,
    private val originalTypes: Map<ExactDeclarationTextRange, ExpressionType>,
) : ReplacementCheck {
    private val original: OriginalFacts =
        analyze(file) { OriginalFacts(errors(file), bindings(BindingText.Original(file))) }

    override fun observe(attempts: List<ReplacementAttempt>): List<AttemptObservation> =
        if (attempts.isEmpty()) emptyList()
        else {
            val source = RewrittenSource.compose(file.text, attempts.map { it.rewrite })
            val copy =
                KtPsiFactory(file.project, false).createFile(file.name, source.text).also { it.originalFile = file }
            analyzeCopy(copy, KaDanglingFileResolutionMode.PREFER_SELF) {
                RewrittenFile(BindingText.Rewritten(copy, file, source), attempts).observe(contextOf<KaSession>())
            }
        }

    private data class OriginalFacts(val errors: Set<CompilerError>, val bindings: Map<NamePlace, Set<BindingTarget>>)

    private inner class RewrittenFile(
        private val text: BindingText.Rewritten,
        private val attempts: List<ReplacementAttempt>,
    ) {
        fun observe(session: KaSession): List<AttemptObservation> = session.observations()

        /**
         * Reads one kind of fact after the other. A failure of one kind can cause each later one, so the first kind
         * with a failure decides this round, and the next round reads the file without the calls that failed.
         */
        private fun KaSession.observations(): List<AttemptObservation> {
            val calls = attempts.map { newCall(it) }
            val names = calls.map { call -> call?.let { names(it) } }
            val own = attempts.indices.map { ownFacts(attempts[it], calls[it], names[it]) }
            return if (own.any { it != AttemptObservation.Verified }) own
            else {
                val errors = attributed(newErrors(), ResidueDetail.COMPILER_ERROR)
                if (errors.any { it != AttemptObservation.Verified }) errors
                else attributed(movedNames(), ResidueDetail.BINDING_MOVED)
            }
        }

        private fun newCall(attempt: ReplacementAttempt): KtCallExpression? =
            text.source.rewrittenCall(attempt.rewrite).let { range ->
                generateSequence(text.file.findElementAt(range.first)) { it.parent }
                    .takeWhile { it !is KtFile && it.textRange.startOffset == range.first }
                    .filterIsInstance<KtExpression>()
                    .filter { it.textRange.endOffset == range.last + 1 }
                    .firstNotNullOfOrNull { it.calledExpression() }
            }

        private fun KaSession.names(call: KtCallExpression): AttemptObservation.Names {
            val constructors =
                intended.constructors.map { constructor ->
                    call.constructorCall(constructor)?.let { binding(it, constructor.target) } ?: NameBinding.UNRESOLVED
                }
            return AttemptObservation.Names(
                binding(call, intended.function),
                constructors.firstOrNull { it != NameBinding.INTENDED } ?: NameBinding.INTENDED,
            )
        }

        private fun KtCallExpression.constructorCall(constructor: IntendedConstructor): KtCallExpression? =
            valueArguments.getOrNull(constructor.argument)?.getArgumentExpression()?.calledExpression()

        private fun KaSession.binding(call: KtCallExpression, target: BindingTarget): NameBinding {
            val callee = call.calleeExpression as? KtReferenceExpression
            val targets = callee?.mainReference?.resolveToSymbols().orEmpty().map { bindingTarget(it, text) }
            return when {
                targets.isEmpty() -> if (isQualifierCaptured(call)) NameBinding.OTHER else NameBinding.UNRESOLVED
                targets.all { it == target } -> NameBinding.INTENDED
                else -> NameBinding.OTHER
            }
        }

        /** A variable or a class with the name of the first package segment hides the package. */
        private fun KaSession.isQualifierCaptured(call: KtCallExpression): Boolean =
            generateSequence(call.withQualifier()) { (it as? KtDotQualifiedExpression)?.receiverExpression }
                .last()
                .let { it as? KtNameReferenceExpression }
                ?.mainReference
                ?.resolveToSymbols()
                .orEmpty()
                .any { it !is KaPackageSymbol }

        private fun KaSession.ownFacts(
            attempt: ReplacementAttempt,
            call: KtCallExpression?,
            names: AttemptObservation.Names?,
        ): AttemptObservation =
            when {
                call == null || names == null -> AttemptObservation.Failed(ResidueDetail.REPLACEMENT_UNRESOLVED)
                names != intendedNames -> names
                !isResolved(call) -> AttemptObservation.Failed(ResidueDetail.REPLACEMENT_UNRESOLVED)
                !typeOf(call.withQualifier()).isShownEqual(originalType(attempt.call.observed.expression)) ->
                    AttemptObservation.Failed(ResidueDetail.RESULT_TYPE_DIFFERS)
                !keepsArgumentTypes(attempt, call) -> AttemptObservation.Failed(ResidueDetail.ARGUMENT_TYPE_DIFFERS)
                else -> AttemptObservation.Verified
            }

        private fun KaSession.isResolved(call: KtCallExpression): Boolean =
            (listOf(call) + intended.constructors.mapNotNull { call.constructorCall(it) }).all {
                it.resolveToCall()?.successfulFunctionCallOrNull() != null
            }

        /** The holes of the new call and the arguments that they take have one order. */
        private fun KaSession.keepsArgumentTypes(attempt: ReplacementAttempt, call: KtCallExpression): Boolean {
            val before = attempt.call.observed.arguments.filter { it.parameter in replacement.holes }
            val after = call.holes()
            return before.size == after.size &&
                before.zip(after).all { (old, new) -> typeOf(new).isShownEqual(originalType(old.expression)) }
        }

        private fun KtCallExpression.holes(): List<KtExpression> =
            replacement.arguments
                .flatMapIndexed { index, argument ->
                    when (argument.value) {
                        is PassedValue.Hole -> listOf(valueArguments[index])
                        is PassedValue.Construct ->
                            valueArguments[index].getArgumentExpression()?.calledExpression()?.valueArguments.orEmpty()
                    }
                }
                .mapNotNull { it.getArgumentExpression() }

        private fun KaSession.newErrors(): List<Int> =
            errors(text.file).mapNotNull { error ->
                val place = text.source.originalOffset(error.offset)
                val known =
                    when (place) {
                        is CounterpartOffset.At -> CompilerError(error.factory, place.offset) in original.errors
                        CounterpartOffset.Absent -> false
                    }
                error.offset.takeUnless { known }
            }

        /** Each place whose name exists in both texts and selects another declaration in the new one. */
        private fun KaSession.movedNames(): List<Int> {
            val current = bindings(text)
            return original.bindings.mapNotNull { (place, before) ->
                when (val offset = text.source.rewrittenOffset(place.offset)) {
                    is CounterpartOffset.At ->
                        offset.offset.takeUnless { current[place.copy(offset = offset.offset)] == before }
                    CounterpartOffset.Absent -> null
                }
            }
        }

        /**
         * Gives each problem to the calls that can cause it: the innermost changed call around it, else the changed
         * calls in the same outer declaration, else each changed call of the file.
         */
        private fun attributed(problems: List<Int>, detail: ResidueDetail): List<AttemptObservation> {
            val calls = attempts.map { text.source.rewrittenCall(it.rewrite) }
            val direct = problems.mapNotNull { problem ->
                calls.filter { problem in it }.minByOrNull { it.last - it.first }
            }
            val causes = direct.ifEmpty { problems.flatMap { callsNear(it, calls) } }.toSet()
            return calls.map { if (it in causes) AttemptObservation.Failed(detail) else AttemptObservation.Verified }
        }

        private fun callsNear(problem: Int, calls: List<IntRange>): List<IntRange> {
            val region =
                generateSequence(text.file.findElementAt(problem)) { it.parent }
                    .takeWhile { it !is KtFile }
                    .lastOrNull { it is KtDeclaration && it !is KtClassOrObject }
                    ?.textRange
            return calls.filter { region?.contains(it.first) == true }.ifEmpty { calls }
        }
    }

    private fun originalType(range: ExactDeclarationTextRange): ExpressionType =
        originalTypes[range] ?: ExpressionType.Unknown
}

private val intendedNames = AttemptObservation.Names(NameBinding.INTENDED, NameBinding.INTENDED)

private data class CompilerError(val factory: String, val offset: Int)

private data class NamePlace(val syntax: Class<out KtReferenceExpression>, val offset: Int)

private fun KaSession.errors(file: KtFile): Set<CompilerError> =
    file
        .collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
        .filter { it.severity == KaSeverity.ERROR }
        .map { error ->
            CompilerError(error.factoryName, (error.textRanges.firstOrNull() ?: error.psi.textRange).startOffset)
        }
        .toSet()

/** What each name, call and index of the text selects, except in the package and import lines. */
private fun KaSession.bindings(text: BindingText): Map<NamePlace, Set<BindingTarget>> =
    PsiTreeUtil.collectElementsOfType(text.file, KtReferenceExpression::class.java)
        .filter { PsiTreeUtil.getParentOfType(it, KtImportList::class.java, KtPackageDirective::class.java) == null }
        .associate { name ->
            NamePlace(name.javaClass, name.placeOffset()) to
                name.references
                    .filterIsInstance<KtReference>()
                    .flatMap { it.resolveToSymbols() }
                    .map { bindingTarget(it, text) }
                    .toSet()
        }

/** A call and an index expression can start with a changed call, so their arguments give their place. */
private fun KtReferenceExpression.placeOffset(): Int =
    when (this) {
            is KtCallExpression -> valueArgumentList ?: lambdaArguments.firstOrNull() ?: this
            is KtArrayAccessExpression -> indicesNode
            else -> this
        }
        .textRange
        .startOffset

/** The call that this expression is, with or without a package qualifier. */
internal fun KtExpression.calledExpression(): KtCallExpression? =
    when (this) {
        is KtCallExpression -> this
        is KtDotQualifiedExpression -> selectorExpression as? KtCallExpression
        else -> null
    }

private fun KtCallExpression.withQualifier(): KtExpression =
    (parent as? KtDotQualifiedExpression)?.takeIf { it.selectorExpression === this } ?: this
