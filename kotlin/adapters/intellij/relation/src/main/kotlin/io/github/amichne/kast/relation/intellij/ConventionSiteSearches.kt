package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationEndpoint

/** Selects the search for the sites of one syntax that can call [subject]. */
internal class ConventionSiteSearches(
    private val project: Project,
    private val endpoint: RelationEndpoint,
    private val subject: PsiNamedElement,
    private val counterparts: SubjectCounterparts,
    private val projection: IntellijK2RelationProjection,
    private val calls: ComponentCallReuse,
) {
    private val observation = projection.observation

    /**
     * [ComponentCallSearch] compares an entry with one place, so a subject with counterparts keeps the search that
     * leaves each entry to confirmation.
     */
    fun inventory(syntax: ConventionSiteSyntax, searched: CompiledRelationScope): ConventionSiteSearch =
        if (syntax is ConventionSiteSyntax.Destructuring && counterparts.searched.isEmpty())
            ComponentCallSearch(
                project = project,
                syntax = syntax,
                files = observation.conventionSiteScope(project, subject, searched),
                subject = DeclarationPlace(endpoint),
                projection = projection,
                calls = calls,
            )
        else eachInventory(syntax, searched)

    /** Each declaration that stands for the subject has its own callers, so each has its own inventory. */
    private fun eachInventory(syntax: ConventionSiteSyntax, searched: CompiledRelationScope): ConventionSiteSearch =
        ConventionSiteSearch.All(
            (listOf(subject) + counterparts.declarations).map { target ->
                observation.conventionSiteInventory(
                    project = project,
                    subject = target,
                    syntax = syntax,
                    searched = searched,
                )
            }
        )
}
