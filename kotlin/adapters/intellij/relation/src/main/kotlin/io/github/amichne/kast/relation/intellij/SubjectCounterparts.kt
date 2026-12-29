@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationReferenceTargetFailure
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtTypeAlias

/**
 * The other declarations of a multiplatform subject. A call that the compiler binds to an `expect` declaration runs the
 * `actual` one of the target platform, so a use of either is a use of both.
 */
internal sealed interface SubjectCounterparts {
    /** Each declaration that a use of the subject can name. */
    val declarations: List<PsiNamedElement>

    /** The class that a typealias stands for. The constructors and the subclasses of that class are its own too. */
    val classes: List<PsiNamedElement>

    /** Each declaration whose rows are rows of the subject. */
    val searched: List<PsiNamedElement>
        get() = declarations + classes

    /** The subject has one declaration. */
    data object None : SubjectCounterparts {
        override val declarations: List<PsiNamedElement> = emptyList()
        override val classes: List<PsiNamedElement> = emptyList()
    }

    /**
     * The subject is `actual`. [declarations] holds each `expect` that the compiler matches it with, and [siblings] the
     * `actual` declarations of the other platforms.
     */
    data class Expects(
        override val declarations: List<PsiNamedElement>,
        val siblings: List<PsiNamedElement>,
        override val classes: List<PsiNamedElement> = emptyList(),
    ) : SubjectCounterparts

    /**
     * The subject is `expect`. [declarations] holds each `actual` that the compiler matches with it, and [inheriting]
     * each `actual` class that only inherits it.
     */
    data class Actuals(
        override val declarations: List<PsiNamedElement>,
        override val classes: List<PsiNamedElement>,
        val inheriting: List<PsiNamedElement>,
    ) : SubjectCounterparts

    /** The subject is a record component. A call of [accessor] reads it, and a search for the subject can miss it. */
    data class Accessor(val accessor: PsiMethod) : SubjectCounterparts {
        override val declarations: List<PsiNamedElement> = listOf(accessor)
        override val classes: List<PsiNamedElement> = emptyList()
    }

    companion object {
        fun of(plan: IntellijRelationPlan, observation: IntellijReadObservation): SubjectCounterparts =
            when (plan) {
                is IntellijRelationPlan.References ->
                    (plan.subject as? PsiRecordComponent)?.accessorSearchedApart()?.let(::Accessor)
                        ?: of(
                            plan.subject,
                            observation,
                            throughClass =
                                when (plan.confirmation) {
                                    // A name of a class is not a name of its typealias.
                                    is IntellijReferenceConfirmationPlan.ExactSymbol -> false
                                    IntellijReferenceConfirmationPlan.ClassConstruction -> true
                                },
                        )
                is IntellijRelationPlan.Definitions ->
                    when (val subject = plan.subject) {
                        is KtTypeAlias -> ofAlias(subject, observation)
                        else -> of(subject, observation, throughClass = true)
                    }
                is IntellijRelationPlan.Callees,
                is IntellijRelationPlan.Supers -> None
            }

        /** The declarations below a typealias are the declarations below its class. */
        private fun ofAlias(alias: KtTypeAlias, observation: IntellijReadObservation): SubjectCounterparts =
            when (val aliased = CounterpartReader(observation).aliasedClass(alias)) {
                null -> None
                else ->
                    when (val found = of(aliased, observation, throughClass = true)) {
                        None -> Expects(emptyList(), emptyList(), classes = listOf(aliased))
                        is Expects -> found.copy(classes = found.classes + aliased)
                        is Actuals -> found.copy(classes = found.classes + aliased)
                        is Accessor -> found
                    }
            }

        private fun of(
            subject: PsiNamedElement,
            observation: IntellijReadObservation,
            throughClass: Boolean,
        ): SubjectCounterparts {
            val reader = CounterpartReader(observation)
            val found =
                when (subject) {
                    is KtNamedDeclaration -> ofRole(subject, reader, throughClass)
                    else -> ofCommon(subject, reader, throughClass)
                }
            return when (found) {
                None -> None
                is Expects -> if (found.declarations.isEmpty()) None else found
                is Actuals -> if (found.declarations.isEmpty() && found.inheriting.isEmpty()) None else found
                is Accessor -> found
            }
        }

        private fun ofCommon(
            subject: PsiNamedElement,
            reader: CounterpartReader,
            throughClass: Boolean,
        ): SubjectCounterparts =
            reader.expected(
                subject,
                reader.expectsThroughAliases(subject, throughClass) + reader.expectsThroughSubclasses(subject),
            )

        private fun ofRole(
            subject: KtNamedDeclaration,
            reader: CounterpartReader,
            throughClass: Boolean,
        ): SubjectCounterparts =
            when (subject.platformRole()) {
                PlatformRole.COMMON -> ofCommon(subject, reader, throughClass)
                PlatformRole.EXPECT -> {
                    val actuals = reader.actuals(subject)
                    Actuals(
                        declarations = actuals,
                        classes = if (throughClass) reader.aliasedClasses(actuals) else emptyList(),
                        inheriting = reader.inheriting(subject),
                    )
                }
                PlatformRole.ACTUAL ->
                    reader.expected(
                        subject,
                        reader.expects(subject) + reader.expectsThroughSubclasses(subject),
                    )
            }
    }
}

/**
 * Leaves a read open for each class that inherits the subject. A continuation keeps the limitation of its first page.
 */
internal fun SubjectCounterparts.leaveInherited(
    position: RelationReadPosition,
    projection: IntellijK2RelationProjection,
    collector: IntellijRelationCollector,
) {
    val inheriting =
        when (this) {
            is SubjectCounterparts.Actuals -> inheriting
            is SubjectCounterparts.Expects,
            is SubjectCounterparts.Accessor,
            SubjectCounterparts.None -> emptyList()
        }
    when (position) {
        is RelationReadPosition.Resume -> Unit
        RelationReadPosition.Start ->
            inheriting.forEach { actual ->
                val name = (actual as? PsiNameIdentifierOwner)?.nameIdentifier ?: actual
                collector.leaveOpen { inherited(projection.omissionSample(name, TextRange(0, name.textLength))) }
            }
    }
}

/** Which other declarations stand for one subject when the compiler names the target of a reference. */
internal sealed interface TargetCounterparts {
    fun evidence(target: PsiNamedElement): CompilerGroundedSymbolEvidence?

    data object None : TargetCounterparts {
        override fun evidence(target: PsiNamedElement): CompilerGroundedSymbolEvidence? = null
    }

    /** A reference to one of [declarations] is a reference to the subject that [subject] identifies. */
    class Of(
        private val declarations: Set<PsiNamedElement>,
        private val subject: CompilerGroundedSymbolEvidence,
    ) : TargetCounterparts {
        override fun evidence(target: PsiNamedElement): CompilerGroundedSymbolEvidence? = subject.takeIf {
            target in declarations
        }
    }
}

/** Proves that a reference to [target] is a reference to [subject], directly or through a counterpart. */
internal fun TargetCounterparts.confirm(
    subject: RelationEndpoint,
    target: PsiNamedElement,
    evidence: CompilerGroundedSymbolEvidence,
): Refinement<RelationConfirmedReferenceTarget, RelationReferenceTargetFailure> =
    when (val direct = RelationConfirmedReferenceTarget.fromCompiler(subject, evidence)) {
        is Refinement.Refined -> direct
        is Refinement.Rejected ->
            when (val shared = evidence(target)) {
                null -> direct
                else -> RelationConfirmedReferenceTarget.fromCompiler(subject, shared)
            }
    }

/** Confirms one definition edge from [subject], directly or through a counterpart. */
internal fun IntellijK2RelationProjection.confirmDefinition(
    subject: PsiNamedElement,
    counterparts: SubjectCounterparts,
    declaration: PsiNamedElement,
    relation: IntellijDefinitionRelation,
): IntellijK2DefinitionConfirmation {
    when (counterparts) {
        is SubjectCounterparts.Accessor,
        SubjectCounterparts.None -> Unit
        is SubjectCounterparts.Actuals ->
            if (relation.includesActuals() && declaration in counterparts.declarations)
                return IntellijK2DefinitionConfirmation.CONFIRMED
        is SubjectCounterparts.Expects ->
            if (
                // Another `actual` of one `expect` is not below the subject.
                declaration == subject ||
                    declaration in counterparts.siblings ||
                    isOnOtherPlatform(subject, declaration, counterparts)
            )
                return IntellijK2DefinitionConfirmation.DIFFERENT_RELATION
    }
    val confirmations = (listOf(subject) + counterparts.searched).map { confirmDefinition(it, declaration, relation) }
    return confirmations.firstOrNull { it == IntellijK2DefinitionConfirmation.CONFIRMED } ?: confirmations.first()
}

/** A declaration that sees the `actual` of another platform, and not the subject, never runs with the subject. */
private fun IntellijK2RelationProjection.isOnOtherPlatform(
    subject: PsiNamedElement,
    declaration: PsiNamedElement,
    expects: SubjectCounterparts.Expects,
): Boolean =
    observation.observedAnalyze(declaration.kaModule(null)) {
        !subject.canBeAnalysed() && expects.siblings.any { it.canBeAnalysed() }
    }
