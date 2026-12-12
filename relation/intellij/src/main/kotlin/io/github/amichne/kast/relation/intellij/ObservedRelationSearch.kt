package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * Counts the executed lazy query and every callback, including excluded sites. Native executor internals are opaque.
 */
internal fun IntellijReadObservation.forEachReference(
    subject: PsiElement,
    scope: GlobalSearchScope,
    admission: NativeRelationScopeAdmission,
    ignoreAccessScope: Boolean = false,
    process: (PsiReference) -> Boolean,
): Boolean =
    try {
        admission.check()
        val partitions =
            if (scope is EnumeratedRelationScope) scope.referencePartitions(admission) else sequenceOf(scope)
        var exhausted = true
        for (partition in partitions) {
            if (!referenceSearch(subject, { admission.wrap(partition) }, ignoreAccessScope, process)) {
                exhausted = false
                break
            }
        }
        exhausted
    } catch (_: NativeRelationScopeStopped) {
        false
    }

internal fun IntellijReadObservation.forEachReference(
    subject: PsiElement,
    scope: LocalSearchScope,
    ignoreAccessScope: Boolean = false,
    process: (PsiReference) -> Boolean,
): Boolean = referenceSearch(subject, { scope }, ignoreAccessScope, process)

private fun IntellijReadObservation.referenceSearch(
    subject: PsiElement,
    scope: () -> SearchScope,
    ignoreAccessScope: Boolean,
    process: (PsiReference) -> Boolean,
): Boolean =
    search(IntellijReadSearch.REFERENCES) { search ->
        com.intellij.openapi.progress.ProgressManager.checkCanceled()
        ReferencesSearch.search(subject, scope(), ignoreAccessScope)
            .forEach(
                Processor { reference ->
                    search.callbackEntered()
                    call(IntellijReadCall.REFERENCE_CALLBACK) {
                        com.intellij.openapi.progress.ProgressManager.checkCanceled()
                        process(reference)
                    }
                }
            )
    }

/** The word index receives its scope restriction before enumeration and applies only syntax checks to a hit. */
internal class KotlinNameSearch(
    val name: Name,
    val scope: GlobalSearchScope,
    val restrict: (GlobalSearchScope) -> SearchScope = { it },
    val eligible: (KtNameReferenceExpression) -> Boolean = { true },
    val reserve: () -> Boolean = { true },
)

/**
 * Enumerates the Kotlin names selected by [query]. The word index selects candidate files before any PSI is read, and
 * only a name that can denote a value reaches [process]. Native reference search filters candidates through resolution,
 * so it drops a name that the compiler cannot resolve; this enumeration keeps such a name for the caller.
 */
internal fun IntellijReadObservation.forEachKotlinName(
    project: Project,
    query: KotlinNameSearch,
    admission: NativeRelationScopeAdmission,
    process: (KtNameReferenceExpression) -> Boolean,
): Boolean =
    try {
        admission.check()
        val kotlin =
            admission.wrap(GlobalSearchScope.getScopeRestrictedByFileTypes(query.scope, KotlinFileType.INSTANCE))
        val word = query.name.asString()
        // The helper can visit several files at once. Reserve and append together, before sorting or any K2
        // analysis. Hold no lock while inspecting PSI or checking scope.
        val sites = mutableListOf<KtNameReferenceExpression>()
        val exhausted =
            search(IntellijReadSearch.REFERENCES) { search ->
                ProgressManager.checkCanceled()
                PsiSearchHelper.getInstance(project)
                    .processElementsWithWord(
                        // The helper offers the occurrence's leaf and then each enclosing element.
                        { element, _ ->
                            if (element is KtNameReferenceExpression && element.getReferencedName() == word) {
                                search.callbackEntered()
                                if (element.canUsePropertySyntax() && query.eligible(element)) {
                                    synchronized(sites) {
                                        if (!query.reserve()) return@processElementsWithWord false
                                        sites += element
                                    }
                                }
                            }
                            true
                        },
                        query.restrict(kotlin),
                        word,
                        UsageSearchContext.IN_CODE,
                        true,
                    )
            }
        exhausted &&
            sites.sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset })).all { site
                ->
                call(IntellijReadCall.REFERENCE_CALLBACK) {
                    ProgressManager.checkCanceled()
                    admission.check()
                    process(site)
                }
            }
    } catch (_: NativeRelationScopeStopped) {
        false
    }

internal fun IntellijReadObservation.forEachDefinition(
    subject: PsiElement,
    scope: GlobalSearchScope,
    admission: NativeRelationScopeAdmission,
    process: (PsiElement) -> Boolean,
): Boolean =
    try {
        search(IntellijReadSearch.DEFINITIONS) { search ->
            DefinitionsScopedSearch.search(subject, admission.wrap(scope), false)
                .forEach(
                    Processor { provider ->
                        search.callbackEntered()
                        call(IntellijReadCall.DEFINITION_CALLBACK) {
                            com.intellij.openapi.progress.ProgressManager.checkCanceled()
                            process(provider)
                        }
                    }
                )
        }
    } catch (_: NativeRelationScopeStopped) {
        false
    }
