package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getReceiverExpression

/**
 * A class name can stand for the class's companion: `Name.member()`, or `Name(...)` through the companion's `invoke`.
 * K2 resolves that name to the companion, so exact equality with a classlike subject fails although the occurrence
 * names that class. Only a reference that K2 resolved to a companion reaches this proof. The companion's own name, as
 * in `Name.Companion`, names the companion and not the class, and so does an import alias of the companion. Any other
 * name there is the class's name or an import alias of it, and the ordinary exact declaration proof then compares the
 * companion's class with the subject.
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

/**
 * In a link such as `[Name.member]`, K2 resolves `Name` to the companion that holds the member, with or without source.
 * The proof for a name in code applies to each such companion. Null when the link names no companion, or names one by
 * its own name only.
 */
internal fun IntellijK2RelationProjection.confirmNamedCompanions(
    reference: KtReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult? {
    val results =
        observation
            .observedAnalyze(reference.element) {
                reference
                    .resolveToSymbols()
                    .filterIsInstance<KaClassSymbol>()
                    .filter { it.classKind == KaClassKind.COMPANION_OBJECT }
                    .map { companionOfClass(it) }
            }
            .map { companion ->
                if (companion == null) IntellijReferenceTargetResult.Unresolved
                else confirmCompanionOwner(reference, companion.owner, companion.name, subject)
            }
    return results.firstOrNull { it is IntellijReferenceTargetResult.Confirmed }
        ?: results.firstOrNull { it == IntellijReferenceTargetResult.Unresolved }
}

/** Whether a name in a link stands for a companion, or for nothing that K2 knows. */
internal fun IntellijK2RelationProjection.linksCompanion(reference: KtReference): Boolean =
    observation.observedAnalyze(reference.element) {
        val symbols = reference.resolveToSymbols()
        symbols.isEmpty() || symbols.any { it is KaClassSymbol && it.classKind == KaClassKind.COMPANION_OBJECT }
    }

private class CompanionOfClass(val owner: KtClassOrObject, val name: String)

private fun IntellijK2RelationProjection.generatedCompanion(reference: KtReference): CompanionOfClass? =
    observation.observedAnalyze(reference.element) {
        val companion = reference.resolveToSymbol() as? KaClassSymbol ?: return@observedAnalyze null
        if (companion.classKind != KaClassKind.COMPANION_OBJECT || companion.psi != null) return@observedAnalyze null
        companionOfClass(companion)
    }

/** Null when the class of this companion has no Kotlin declaration to compare with a subject. */
private fun KaSession.companionOfClass(companion: KaClassSymbol): CompanionOfClass? {
    val owner = (companion.containingSymbol as? KaClassSymbol)?.psi as? KtClassOrObject
    val name = companion.name?.asString()
    return if (owner == null || name == null) null else CompanionOfClass(owner, name)
}

private class WrittenName(val text: String, val isQualified: Boolean)

private fun KtReference.writtenName(): WrittenName? =
    when (val site = element) {
        is KtSimpleNameExpression -> WrittenName(site.getReferencedName(), site.getReceiverExpression() != null)
        is KDocName -> WrittenName(site.getNameText(), site.getQualifier() != null)
        else -> null
    }

/**
 * Whether `import Name.Companion as Alias` gives the companion the [written] name. An alias holds only for a name
 * without a qualifier.
 */
private fun KtReference.isAliasOfCompanion(written: WrittenName, owner: KtClassOrObject, companionName: String?) =
    !written.isQualified &&
        companionName != null &&
        element.containingKtFile.importDirectives
            .filter { it.aliasName == written.text }
            .let { aliased ->
                val companion = owner.fqName?.child(Name.identifier(companionName))
                aliased.isNotEmpty() && aliased.all { it.importedFqName == companion }
            }

private fun IntellijK2RelationProjection.confirmCompanionOwner(
    reference: KtReference,
    owner: KtClassOrObject,
    companionName: String?,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult? {
    val written = reference.writtenName() ?: return null
    if (written.text == companionName && written.text != owner.name) return null
    if (reference.isAliasOfCompanion(written, owner, companionName)) return null
    return when (val confirmed = confirmDeclaration(owner, subject)) {
        is IntellijReferenceTargetResult.Confirmed ->
            if (written.text == companionName) {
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
