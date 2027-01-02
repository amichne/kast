package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.KotlinCallSyntax
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceEvidence
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceSite
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import java.nio.file.Path
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPsiUtil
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
                if (unread.isEmpty && !unread.hasSharedFolders) emptyList()
                else
                    occurrences(request, plan.ownNames()) +
                        when (val rows = UnreadRows.of(plan, observation)) {
                            UnreadRows.None -> emptyList()
                            is UnreadRows.Possible ->
                                sites(
                                    request,
                                    rows.evidence,
                                    SharedFolderFacts(plan.subject, rows.names, rows.rows)::openNames,
                                )
                        }
        }

    /** Leaves the read open for each of [sites]. The search still gives the rows of the source that Kast can read. */
    fun leaveOpen(sites: List<RelationOccurrence>, collector: IntellijRelationCollector) {
        if (sites.isNotEmpty()) collector.leaveOpen { unread(sites) }
    }

    private fun sites(
        request: RelationRequest,
        evidence: UnreadSourceEvidence,
        openNames: (Path) -> Set<String>,
    ): List<RelationOccurrence> {
        val sites =
            unread.sites(
                workspace = request.subject.lease.workspaceRoot,
                scope = request.searchScope,
                constraints = request.searchConstraints,
                evidence = evidence,
                openNames = openNames,
            )
        return occurrences(request, sites)
    }

    private fun occurrences(request: RelationRequest, sites: List<UnreadSourceSite>): List<RelationOccurrence> {
        val workspace = request.subject.lease.workspaceRoot
        return sites.mapNotNull { site ->
            when (
                val file = SymbolDiscoveryFileIdentity.fromBoundary(workspace, site.file, site.file.toUri().toString())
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

/** The names in a shared folder from which the rows of a read come. The rows of other reads come from the uses. */
private fun IntellijRelationPlan.ownNames(): List<UnreadSourceSite> =
    when (this) {
        is IntellijRelationPlan.Callees -> SharedDeclarationNames.inBody(subject)
        is IntellijRelationPlan.Supers -> SharedDeclarationNames.inSupertypes(subject)
        is IntellijRelationPlan.Definitions,
        is IntellijRelationPlan.References -> emptyList()
    }

/** Whether another file can hold a row of a read, and what the text of such a file contains. */
private sealed interface UnreadRows {
    data object None : UnreadRows

    /** [names] are those of the declarations that a row can name. */
    data class Possible(
        val names: Set<String>,
        val evidence: UnreadSourceEvidence,
        val rows: SubjectRows,
    ) : UnreadRows

    companion object {
        fun of(plan: IntellijRelationPlan, observation: IntellijReadObservation): UnreadRows =
            when (plan) {
                // The declaration itself holds each call and each super, and an unread one does not resolve there.
                is IntellijRelationPlan.Callees,
                is IntellijRelationPlan.Supers -> None
                is IntellijRelationPlan.Definitions -> of(plan.subject) { definitions(plan, observation) }
                is IntellijRelationPlan.References -> of(plan.subject) { uses(plan, observation) }
            }

        private fun of(subject: PsiNamedElement, rows: () -> Possible): UnreadRows =
            when {
                subject.isLocal() -> None
                subject.isPrivate() -> rows().let { it.copy(evidence = UnreadSourceEvidence.OfPrivate(it.evidence)) }
                else -> rows()
            }

        private fun definitions(
            plan: IntellijRelationPlan.Definitions,
            observation: IntellijReadObservation,
        ): Possible {
            val names =
                plan.names(observation) { declaration ->
                    if (declaration is KtClassOrObject || declaration is PsiClass)
                        declaration.namesWithSubtypes(observation)
                    else declaration.usedNames()
                }
            return Possible(names, UnreadSourceEvidence.Names(names), SubjectRows.DEFINITIONS)
        }

        private fun uses(
            plan: IntellijRelationPlan.References,
            observation: IntellijReadObservation,
        ): Possible {
            val names = plan.names(observation) { it.usedNames() }
            val syntax = plan.kotlinCallSyntax()
            return Possible(
                names = names,
                rows =
                    when (syntax) {
                        KotlinCallSyntax.None -> SubjectRows.NAMED_USES
                        KotlinCallSyntax.Anywhere,
                        is KotlinCallSyntax.Spelled -> SubjectRows.NAMED_USES_OR_SYNTAX
                    },
                evidence =
                    UnreadSourceEvidence.NamesOrSyntax(
                        names = names,
                        methods = plan.names(observation) { it.methodNames() },
                        kotlin = syntax,
                        propertyByName = plan.subject.isPropertyByName(),
                    ),
            )
        }
    }
}

/** The names of the subject and of each declaration that stands for it on another platform. */
private fun IntellijRelationPlan.names(
    observation: IntellijReadObservation,
    names: (PsiNamedElement) -> Set<String>,
): Set<String> = (listOf(subject) + SubjectCounterparts.of(this, observation).searched).flatMapTo(linkedSetOf(), names)

private fun IntellijRelationPlan.References.kotlinCallSyntax(): KotlinCallSyntax {
    val syntax =
        (listOfNotNull(conventionSyntax) + ConventionSiteSyntax.unreported(subject)).filter {
            it.fileType == KotlinFileType.INSTANCE
        }
    return when {
        syntax.isEmpty() -> KotlinCallSyntax.None
        syntax.any { it.spellings.isEmpty() } -> KotlinCallSyntax.Anywhere
        else -> KotlinCallSyntax.Spelled(syntax.flatMapTo(linkedSetOf(), ConventionSiteSyntax::spellings))
    }
}

/** Another file can name neither a local declaration nor a member of a local class or an anonymous object. */
private fun PsiNamedElement.isLocal(): Boolean = this is KtDeclaration && KtPsiUtil.isLocal(this)

private fun PsiNamedElement.isPrivate(): Boolean =
    when (this) {
        is KtNamedDeclaration -> hasModifier(KtTokens.PRIVATE_KEYWORD)
        // Each use outside the record calls the accessor, which is public.
        is PsiRecordComponent -> false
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

/** Each name that a method of this declaration has. Syntax of another language can call a method without its name. */
private fun PsiNamedElement.methodNames(): Set<String> =
    when (this) {
        is KtNamedFunction,
        is PsiRecordComponent,
        is PsiMethod -> (listOf(name) + javaMembers().map { it.usedName }).filterNotNullTo(linkedSetOf())
        else -> emptySet()
    }

/** Groovy calls `get("b")` for `a.b` and `set("b", value)` for `a.b = value`. */
private fun PsiNamedElement.isPropertyByName(): Boolean {
    val parameters =
        when (this) {
            is KtNamedFunction -> valueParameters.map { it.typeReference?.text.orEmpty() }
            is PsiMethod -> parameterList.parameters.map { it.type.canonicalText }
            else -> emptyList()
        }
    val key = parameters.firstOrNull()?.substringAfterLast('.')
    return key == "String" && ((name == "get" && parameters.size == 1) || (name == "set" && parameters.size == 2))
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
