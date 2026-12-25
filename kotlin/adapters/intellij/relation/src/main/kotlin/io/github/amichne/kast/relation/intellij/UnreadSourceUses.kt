package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceEvidence
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** The places in source that no import can read where a row of one relation read can be. */
internal class UnreadSourceUses(
    private val unread: UnreadSources,
    private val observation: IntellijReadObservation,
) {
    /** A continuation keeps the limitation of its first page, so only that page looks. */
    fun of(request: RelationRequest, plan: IntellijRelationPlan): List<RelationOccurrence> =
        when (request.position) {
            is RelationReadPosition.Resume -> emptyList()
            RelationReadPosition.Start ->
                if (unread.isEmpty) emptyList()
                else
                    when (val rows = UnreadRows.of(plan, observation)) {
                        UnreadRows.None -> emptyList()
                        is UnreadRows.Possible -> sites(request, rows.evidence)
                    }
        }

    /** Leaves the read open for each of [sites]. The search still gives the rows of the source that Kast can read. */
    fun leaveOpen(sites: List<RelationOccurrence>, collector: IntellijRelationCollector) {
        if (sites.isNotEmpty()) collector.leaveUnread(sites)
    }

    private fun sites(request: RelationRequest, evidence: UnreadSourceEvidence): List<RelationOccurrence> {
        val workspace = request.subject.lease.workspaceRoot
        return unread
            .sites(
                workspace = workspace,
                scope = request.searchScope,
                constraints = request.searchConstraints,
                evidence = evidence,
            )
            .mapNotNull { site ->
                when (
                    val file =
                        SymbolDiscoveryFileIdentity.fromBoundary(workspace, site.file, site.file.toUri().toString())
                ) {
                    is Refinement.Rejected -> null
                    is Refinement.Refined ->
                        when (val occurrence = RelationOccurrence.fromBoundary(file.value, site.start, site.end)) {
                            is Refinement.Rejected -> null
                            is Refinement.Refined -> occurrence.value
                        }
                }
            }
    }
}

/** Whether another file can hold a row of a read, and what the text of such a file contains. */
private sealed interface UnreadRows {
    data object None : UnreadRows

    data class Possible(val evidence: UnreadSourceEvidence) : UnreadRows

    companion object {
        fun of(plan: IntellijRelationPlan, observation: IntellijReadObservation): UnreadRows =
            when (plan) {
                // The declaration itself holds each call and each super, and an unread one does not resolve there.
                is IntellijRelationPlan.Callees,
                is IntellijRelationPlan.Supers -> None
                is IntellijRelationPlan.Definitions ->
                    when {
                        plan.subject.isLocalToFile() -> None
                        plan.subject is KtClassOrObject || plan.subject is PsiClass ->
                            Possible(UnreadSourceEvidence.Names(plan.subject.namesWithSubtypes(observation)))
                        else -> Possible(UnreadSourceEvidence.Names(plan.subject.usedNames()))
                    }
                is IntellijRelationPlan.References ->
                    when {
                        plan.subject.isLocalToFile() -> None
                        plan.conventionSyntax != null || ConventionSiteSyntax.unreported(plan.subject).isNotEmpty() ->
                            Possible(UnreadSourceEvidence.NamesOrSyntax(plan.subject.usedNames()))
                        else -> Possible(UnreadSourceEvidence.Names(plan.subject.usedNames()))
                    }
            }
    }
}

private fun PsiNamedElement.isLocalToFile(): Boolean =
    when (this) {
        is KtProperty -> isLocal || hasModifier(KtTokens.PRIVATE_KEYWORD)
        is KtNamedFunction -> isLocal || hasModifier(KtTokens.PRIVATE_KEYWORD)
        is KtClassOrObject -> isLocal || hasModifier(KtTokens.PRIVATE_KEYWORD)
        is KtNamedDeclaration -> hasModifier(KtTokens.PRIVATE_KEYWORD)
        is PsiMember -> hasModifierProperty(PsiModifier.PRIVATE)
        else -> false
    }

/** Each name by which Kotlin or Java source in another file can use this declaration. */
private fun PsiNamedElement.usedNames(): Set<String> {
    val names = linkedSetOf<String>()
    name?.let(names::add)
    javaMembers().mapNotNullTo(names) { it.usedName }
    accessorPropertyNames().mapTo(names) { it.asString() }
    val named = namingClass()
    if (named != null) names += named.namesWithAliases()
    return names
}

/** The class that a use of this declaration names: the class of a constructor, a companion object or a class. */
private fun PsiNamedElement.namingClass(): PsiNamedElement? =
    when (this) {
        is KtObjectDeclaration -> if (isCompanion()) containingClassOrObject else this
        is KtClassOrObject -> this
        is PsiClass -> this
        is PsiMethod -> containingClass?.takeIf { isConstructor }
        is KtConstructor<*> -> getContainingClassOrObject()
        else -> null
    }

/**
 * An unread subtype names a supertype: the subject, a subtype that Kast can read, or an unread subtype of one of them.
 * Without one of these names in unread source, there is no unread subtype.
 */
private fun PsiNamedElement.namesWithSubtypes(observation: IntellijReadObservation): Set<String> {
    val names = usedNames().toMutableSet()
    observation.forEachSubtype(this, GlobalSearchScope.projectScope(project)) { subtype ->
        (subtype as? PsiNamedElement)?.let { names += it.namesWithAliases() }
    }
    return names
}

private fun PsiNamedElement.namesWithAliases(): Set<String> {
    val names = linkedSetOf<String>()
    val pending = ArrayDeque(listOfNotNull(name))
    while (pending.isNotEmpty()) {
        val next = pending.removeFirst()
        if (!names.add(next)) continue
        KotlinTypeAliasByExpansionShortNameIndex[next, project, GlobalSearchScope.allScope(project)].mapNotNullTo(
            pending
        ) {
            it.name
        }
    }
    return names
}
