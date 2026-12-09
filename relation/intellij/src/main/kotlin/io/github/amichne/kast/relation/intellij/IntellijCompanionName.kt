package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * A class name can stand for the class's companion: `Name.member()`, or `Name(...)` through the companion's `invoke`.
 * K2 resolves that name to the companion, so exact equality with a classlike subject fails although the occurrence
 * names that class. Only a reference that K2 resolved to a companion reaches this proof. The companion's own name, as
 * in `Name.Companion`, names the companion and not the class. Any other name there is the class's name or an import
 * alias of it, and the ordinary exact declaration proof then compares the companion's class with the subject.
 *
 * A companion with its class's name leaves the two readings of the name apart only by position, which this proof does
 * not read: such an occurrence stays unresolved, never different.
 */
internal fun IntellijK2RelationProjection.confirmCompanionNameReference(
    reference: KtReference,
    resolved: PsiNamedElement,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult? {
    val companion = (resolved as? KtObjectDeclaration)?.takeIf { it.isCompanion() } ?: return null
    val owner = companion.containingClassOrObject ?: return null
    val written = (reference.element as? KtSimpleNameExpression)?.getReferencedName() ?: return null
    if (written == companion.name && written != owner.name) return null
    return when (val confirmed = confirmDeclaration(owner, subject)) {
        is IntellijReferenceTargetResult.Confirmed ->
            if (written == companion.name) {
                observation.terminated(IntellijReadTermination.K2_COMPANION_NAMED_AS_ITS_CLASS)
                IntellijReferenceTargetResult.Unresolved
            } else IntellijReferenceTargetResult.Confirmed(confirmed.target, IntellijReferenceNaming.COMPANION)
        IntellijReferenceTargetResult.Different,
        IntellijReferenceTargetResult.Unresolved -> confirmed
    }
}

/**
 * Syntax fixes the context of an import, a type, a label and a callable reference. Only a plain code occurrence can
 * stand for a companion.
 */
internal fun RelationReferenceContext.named(naming: IntellijReferenceNaming): RelationReferenceContext =
    when (naming) {
        IntellijReferenceNaming.DECLARATION -> this
        IntellijReferenceNaming.COMPANION ->
            when (this) {
                RelationReferenceContext.CODE -> RelationReferenceContext.COMPANION
                RelationReferenceContext.IMPORT,
                RelationReferenceContext.ALIASED_IMPORT,
                RelationReferenceContext.TYPE,
                RelationReferenceContext.CALLABLE_REFERENCE,
                RelationReferenceContext.LABEL,
                RelationReferenceContext.COMPANION,
                RelationReferenceContext.FILE_ANNOTATION -> this
            }
    }
