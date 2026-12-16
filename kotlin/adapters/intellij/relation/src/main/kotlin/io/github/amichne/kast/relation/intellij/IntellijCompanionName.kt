package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtClassOrObject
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
    return confirmCompanionOwner(reference, owner, companion.name, subject)
}

/**
 * A compiler plugin can give a class a companion with no source, as the serialization plugin does for `Name` in
 * `Name.serializer()`. K2 resolves the name to that companion, and the companion's class has source, so the same name
 * proof applies to that class. The companion's own name names the companion, which cannot be a subject because it has
 * no source. Any other resolution that K2 cannot place stays unresolved.
 */
internal fun IntellijK2RelationProjection.confirmGeneratedCompanion(
    reference: KtReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    val companion = generatedCompanion(reference) ?: return IntellijReferenceTargetResult.Unresolved
    observation.terminated(IntellijReadTermination.K2_GENERATED_COMPANION_RESOLVED)
    return confirmCompanionOwner(reference, companion.owner, companion.name, subject)
        ?: IntellijReferenceTargetResult.Different
}

private class GeneratedCompanion(val owner: KtClassOrObject, val name: String)

private fun IntellijK2RelationProjection.generatedCompanion(reference: KtReference): GeneratedCompanion? =
    observation.observedAnalyze(reference.element) {
        val companion = reference.resolveToSymbol() as? KaClassSymbol ?: return@observedAnalyze null
        if (companion.classKind != KaClassKind.COMPANION_OBJECT || companion.psi != null) return@observedAnalyze null
        val owner = (companion.containingSymbol as? KaClassSymbol)?.psi as? KtClassOrObject
        val name = companion.name?.asString()
        if (owner == null || name == null) null else GeneratedCompanion(owner, name)
    }

private fun IntellijK2RelationProjection.confirmCompanionOwner(
    reference: KtReference,
    owner: KtClassOrObject,
    companionName: String?,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult? {
    val written = (reference.element as? KtSimpleNameExpression)?.getReferencedName() ?: return null
    if (written == companionName && written != owner.name) return null
    return when (val confirmed = confirmDeclaration(owner, subject)) {
        is IntellijReferenceTargetResult.Confirmed ->
            if (written == companionName) {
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
