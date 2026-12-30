package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import org.jetbrains.kotlin.idea.references.KtInvokeFunctionReference
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtConstructorCalleeExpression
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtLabelReferenceExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTypeReference

internal enum class IntellijExactReferenceShape {
    ANY,
    CALL,
    TYPE,
}

internal enum class IntellijDefinitionRelation {
    /** Every declaration below the subject. A change to the subject can also require a change to an abstract one. */
    IMPLEMENTATIONS,
    /** The declarations below the subject that a call can run. An abstract declaration has no body to run. */
    RUNNABLE_IMPLEMENTATIONS,
    INHERITORS,
    OVERRIDES,
    SUPERS;

    /** An `actual` declaration implements its `expect`. It inherits from it or overrides it in no other sense. */
    fun includesActuals(): Boolean =
        when (this) {
            IMPLEMENTATIONS,
            RUNNABLE_IMPLEMENTATIONS -> true
            INHERITORS,
            OVERRIDES,
            SUPERS -> false
        }
}

internal sealed interface IntellijRelationPlanKind {
    data class ExactReferences(val shape: IntellijExactReferenceShape) : IntellijRelationPlanKind

    data object ClassConstructionCallers : IntellijRelationPlanKind

    data object Callees : IntellijRelationPlanKind

    data class Definitions(val relation: IntellijDefinitionRelation) : IntellijRelationPlanKind

    data object Supers : IntellijRelationPlanKind

    companion object {
        /**
         * Proof transition: `(RelationMeaning, CompilerSymbolKind) -> IntellijRelationPlanKind`.
         *
         * Establishes one request-local enumeration and K2-confirmation policy. A classlike caller request gains
         * constructor-ownership confirmation; every other reference request retains exact-symbol confirmation. Raw
         * meaning and kind extraction ends at relation planning.
         */
        fun derive(
            meaning: RelationMeaning,
            subjectKind: CompilerSymbolKind,
        ): IntellijRelationPlanKind =
            when (meaning) {
                RelationMeaning.References -> ExactReferences(IntellijExactReferenceShape.ANY)
                RelationMeaning.Callers ->
                    if (subjectKind == CompilerSymbolKind.CLASSLIKE) {
                        ClassConstructionCallers
                    } else {
                        ExactReferences(IntellijExactReferenceShape.CALL)
                    }
                RelationMeaning.TypeUses -> ExactReferences(IntellijExactReferenceShape.TYPE)
                RelationMeaning.Callees -> Callees
                RelationMeaning.Implementations -> Definitions(IntellijDefinitionRelation.IMPLEMENTATIONS)
                RelationMeaning.Inheritors -> Definitions(IntellijDefinitionRelation.INHERITORS)
                RelationMeaning.Overrides -> Definitions(IntellijDefinitionRelation.OVERRIDES)
                RelationMeaning.Supers -> Supers
            }
    }
}

internal sealed interface IntellijRelationPlan {
    val subject: PsiNamedElement

    data class References(
        override val subject: PsiNamedElement,
        val endpoint: RelationEndpoint,
        val confirmation: IntellijReferenceConfirmationPlan,
    ) : IntellijRelationPlan {
        /** How Kotlin source names the subject. */
        val kotlinTarget: KotlinUseTarget by lazy { KotlinUseTarget.of(subject) }

        /** The syntax that calls the subject without its name. */
        val conventionSyntax: ConventionSiteSyntax? by lazy { subject.conventionSyntax() }
    }

    data class Callees(override val subject: PsiNamedElement) : IntellijRelationPlan

    data class Definitions(
        override val subject: PsiNamedElement,
        val relation: IntellijDefinitionRelation,
    ) : IntellijRelationPlan

    data class Supers(override val subject: PsiNamedElement) : IntellijRelationPlan
}

internal sealed interface IntellijReferenceConfirmationPlan {
    data class ExactSymbol(val shape: IntellijExactReferenceShape) : IntellijReferenceConfirmationPlan

    data object ClassConstruction : IntellijReferenceConfirmationPlan
}

internal sealed interface IntellijRelationReferenceAdmission {
    data object Skipped : IntellijRelationReferenceAdmission

    sealed interface Admitted : IntellijRelationReferenceAdmission {
        val reference: KtReference

        data class ExactSymbol(
            override val reference: KtReference,
            val plan: IntellijRelationPlan.References,
        ) : Admitted

        class ClassConstruction
        private constructor(
            override val reference: KtReference,
            val selectedClass: PsiNamedElement,
            val endpoint: RelationEndpoint,
        ) : Admitted {
            companion object {
                /**
                 * Proof transition: `(KtReference, PsiNamedElement, RelationEndpoint) ->
                 * IntellijRelationReferenceAdmission`.
                 *
                 * An admitted result retains the exact selected endpoint and establishes that the reference occupies
                 * the callee range of a Kotlin call. Skipped is the closed non-call shape. Raw PSI remains inside the
                 * request-local relation adapter and may be read only by K2 confirmation.
                 */
                fun admit(
                    reference: KtReference,
                    selectedClass: PsiNamedElement,
                    endpoint: RelationEndpoint,
                ): IntellijRelationReferenceAdmission =
                    if (reference.element.isCallCallee()) {
                        ClassConstruction(reference, selectedClass, endpoint)
                    } else {
                        Skipped
                    }

                /** The compiler inlines `::Type` into its inline call, so the reference constructs as a call does. */
                fun inlined(
                    supply: CallableReferenceSupply.Inlined,
                    selectedClass: PsiNamedElement,
                    endpoint: RelationEndpoint,
                ): ClassConstruction = ClassConstruction(supply.reference, selectedClass, endpoint)

                /**
                 * A constructor reference that the compiler passes as a function object names a constructor without
                 * calling it. Confirmation proves the constructor's class; the reference stays a callable value.
                 */
                fun callableValue(
                    supply: CallableReferenceSupply.Value,
                    selectedClass: PsiNamedElement,
                    endpoint: RelationEndpoint,
                ): ClassConstruction = ClassConstruction(supply.reference, selectedClass, endpoint)
            }
        }
    }
}

/**
 * Proof transition: `(IntellijRelationSubjectLookup.Found, RelationRequest) -> IntellijRelationPlan`.
 *
 * Establishes a closed request-local plan only after exact PSI and K2 subject revalidation. The plan preserves the
 * selected declaration and exact endpoint through enumeration and confirmation. Live PSI may be extracted only by the
 * request-local search and K2 projection.
 */
internal fun IntellijRelationSubjectLookup.Found.plan(request: RelationRequest): IntellijRelationPlan =
    when (val kind = IntellijRelationPlanKind.derive(request.meaning, evidence.kind)) {
        is IntellijRelationPlanKind.ExactReferences ->
            IntellijRelationPlan.References(
                declaration,
                request.subject,
                IntellijReferenceConfirmationPlan.ExactSymbol(kind.shape),
            )
        IntellijRelationPlanKind.ClassConstructionCallers ->
            IntellijRelationPlan.References(
                declaration,
                request.subject,
                IntellijReferenceConfirmationPlan.ClassConstruction,
            )
        IntellijRelationPlanKind.Callees -> IntellijRelationPlan.Callees(declaration)
        is IntellijRelationPlanKind.Definitions ->
            IntellijRelationPlan.Definitions(
                declaration,
                kind.relation,
            )
        IntellijRelationPlanKind.Supers -> IntellijRelationPlan.Supers(declaration)
    }

/**
 * Proof transition: `(IntellijRelationPlan.References, KtReference) -> IntellijRelationReferenceAdmission`.
 *
 * Admitted variants carry the exact proof required by their K2 confirmation policy. Skipped is a closed nonmatching PSI
 * shape. Raw PSI remains inside the request-local relation adapter.
 */
internal fun IntellijRelationPlan.References.admit(
    reference: KtReference,
    observation: IntellijReadObservation = IntellijReadObservation.None,
): IntellijRelationReferenceAdmission =
    when (val plan = confirmation) {
        is IntellijReferenceConfirmationPlan.ExactSymbol ->
            if (
                plan.shape.admits(reference, observation) ||
                    plan.shape.admitsPropertyCall(reference, subject, observation)
            ) {
                IntellijRelationReferenceAdmission.Admitted.ExactSymbol(reference, this)
            } else {
                IntellijRelationReferenceAdmission.Skipped
            }
        IntellijReferenceConfirmationPlan.ClassConstruction ->
            IntellijRelationReferenceAdmission.Admitted.ClassConstruction.admit(reference, subject, endpoint)
    }.also { admitted ->
        observation.count(
            when (admitted) {
                is IntellijRelationReferenceAdmission.Admitted -> IntellijReadCounter.RELATION_REFERENCE_SHAPES_ADMITTED
                IntellijRelationReferenceAdmission.Skipped -> IntellijReadCounter.RELATION_REFERENCE_SHAPES_SKIPPED
            }
        )
    }

private fun IntellijExactReferenceShape.admits(
    reference: KtReference,
    observation: IntellijReadObservation,
): Boolean =
    // A jump label such as `return@Name` names a lambda, function body or loop, never a declaration. Native search
    // still offers it for a same-named declaration, so its shape is closed before K2 confirmation. A receiver label in
    // `this@Name` or `super@Name` names its enclosing declaration and stays admitted.
    !reference.element.isJumpLabel() &&
        when (this) {
            IntellijExactReferenceShape.ANY -> true
            IntellijExactReferenceShape.CALL ->
                reference.hasCallShape() && !reference.element.readsStoredValueByName(observation)
            IntellijExactReferenceShape.TYPE ->
                PsiTreeUtil.getParentOfType(reference.element, KtTypeReference::class.java, false) != null
        }

/**
 * An implicit invoke reference owns the entire call, including arguments, rather than its callee name. The native
 * reference type proves the call shape; K2 confirmation still proves the selected target.
 */
internal fun KtReference.hasCallShape(): Boolean =
    this is KtInvokeFunctionReference || element.isCallCallee() || element.isConventionCallSite()

/** A name calls a Java accessor through property syntax, or a Kotlin property whose access can run code. */
private fun IntellijExactReferenceShape.admitsPropertyCall(
    reference: KtReference,
    subject: PsiNamedElement,
    observation: IntellijReadObservation,
): Boolean =
    this == IntellijExactReferenceShape.CALL &&
        (reference.usesAccessorOf(subject) || observation.accessCallsProperty(reference, subject))

/**
 * Kotlin property syntax calls a Java accessor without a call expression. Only a name that the compiler's naming rule
 * derives from the subject's name can do so. K2 confirmation then proves that the name resolves to the Java property
 * and that the site calls the subject.
 */
internal fun KtReference.usesAccessorOf(subject: PsiNamedElement): Boolean {
    val site = element as? KtNameReferenceExpression ?: return false
    return site.canUsePropertySyntax() && site.getReferencedNameAsName() in subject.accessorPropertyNames()
}

private fun PsiElement.isJumpLabel(): Boolean {
    if (this !is KtLabelReferenceExpression) return false
    val jump = PsiTreeUtil.getParentOfType(this, KtExpressionWithLabel::class.java, true) ?: return false
    return jump.getTargetLabel() == this &&
        (jump is KtReturnExpression || jump is KtBreakExpression || jump is KtContinueExpression)
}

/**
 * The name that a call selects. A callee can hold other names, such as the label in `this@name(argument)` or the type
 * argument in `Base<Argument>()`. The call does not select those.
 */
internal fun PsiElement.isCallCallee(): Boolean {
    val call = PsiTreeUtil.getParentOfType(this, KtCallElement::class.java, false) ?: return false
    return call.calleeExpression?.selectedName() === this
}

private tailrec fun KtExpression.selectedName(): KtExpression? =
    when (this) {
        is KtConstructorCalleeExpression -> constructorReferenceExpression
        is KtParenthesizedExpression -> expression?.selectedName()
        is KtLabeledExpression -> baseExpression?.selectedName()
        is KtAnnotatedExpression -> baseExpression?.selectedName()
        is KtPostfixExpression -> baseExpression?.selectedName()
        else -> this
    }

/**
 * Proof transition: `(IntellijRelationPlan.References, CallableReferenceSupply.Inlined) -> Admitted`.
 *
 * An inlined callable reference is a call of its callable in the function that encloses the inline call, so it takes
 * the call shape without a call expression. K2 confirmation still proves the selected target.
 */
internal fun IntellijRelationPlan.References.admitInlined(
    supply: CallableReferenceSupply.Inlined,
    observation: IntellijReadObservation = IntellijReadObservation.None,
): IntellijRelationReferenceAdmission.Admitted =
    when (confirmation) {
        is IntellijReferenceConfirmationPlan.ExactSymbol ->
            IntellijRelationReferenceAdmission.Admitted.ExactSymbol(supply.reference, this)
        IntellijReferenceConfirmationPlan.ClassConstruction ->
            IntellijRelationReferenceAdmission.Admitted.ClassConstruction.inlined(supply, subject, endpoint)
    }.also { observation.count(IntellijReadCounter.RELATION_REFERENCE_SHAPES_ADMITTED) }

/** Shape filtering remains separate from Java resolution and K2 identity confirmation. */
internal fun IntellijRelationPlan.References.admitsJava(reference: com.intellij.psi.PsiReference): Boolean =
    when (val plan = confirmation) {
        IntellijReferenceConfirmationPlan.ClassConstruction -> reference.isJavaCall()
        is IntellijReferenceConfirmationPlan.ExactSymbol ->
            when (plan.shape) {
                IntellijExactReferenceShape.ANY -> true
                IntellijExactReferenceShape.CALL -> reference.isJavaCall()
                IntellijExactReferenceShape.TYPE ->
                    PsiTreeUtil.getParentOfType(
                        reference.element,
                        com.intellij.psi.PsiTypeElement::class.java,
                        false,
                    ) != null
            }
    }

internal fun com.intellij.psi.PsiReference.isJavaCall(): Boolean =
    this is JavaImplicitCallReference || element is com.intellij.psi.PsiEnumConstant || element.isJavaCallCallee()

/** The name that a Java call selects. Its qualifier and its type arguments are other names, which it does not call. */
private fun PsiElement.isJavaCallCallee(): Boolean {
    if (isJavaMethodReference()) return true
    val call = PsiTreeUtil.getParentOfType(this, com.intellij.psi.PsiCallExpression::class.java, false) ?: return false
    val callee =
        when (call) {
            is com.intellij.psi.PsiNewExpression -> call.classOrAnonymousClassReference
            is com.intellij.psi.PsiMethodCallExpression -> call.methodExpression
            else -> null
        }
    return callee != null && (this === callee || this === callee.referenceNameElement)
}
