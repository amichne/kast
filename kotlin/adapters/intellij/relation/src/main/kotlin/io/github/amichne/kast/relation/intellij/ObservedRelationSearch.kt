package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.search
import java.util.TreeMap
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchOptions
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchParameters
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Counts the executed lazy query and every callback, including excluded sites. Native executor internals are opaque.
 */
internal fun IntellijReadObservation.forEachReference(
    subject: PsiElement,
    scope: GlobalSearchScope,
    admission: NativeRelationScopeAdmission,
    conventions: NativeConventionSearch = NativeConventionSearch.FOLLOW_TYPES,
    process: (PsiReference) -> Boolean,
): Boolean =
    try {
        admission.check()
        val partitions =
            if (scope is EnumeratedRelationScope) scope.referencePartitions(admission) else sequenceOf(scope)
        var exhausted = true
        for (partition in partitions) {
            if (
                !referenceSearch(
                    subject = subject,
                    scope = { admission.wrap(partition) },
                    access = NativeAccessScope.of(subject),
                    conventions = conventions,
                    process = process,
                )
            ) {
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
    process: (PsiReference) -> Boolean,
): Boolean =
    referenceSearch(
        subject = subject,
        scope = { scope },
        access = NativeAccessScope.of(subject),
        conventions = NativeConventionSearch.FOLLOW_TYPES,
        process = process,
    )

private fun IntellijReadObservation.referenceSearch(
    subject: PsiElement,
    scope: () -> SearchScope,
    access: NativeAccessScope,
    conventions: NativeConventionSearch,
    process: (PsiReference) -> Boolean,
): Boolean =
    search(IntellijReadSearch.REFERENCES) { search ->
        com.intellij.openapi.progress.ProgressManager.checkCanceled()
        ReferencesSearch.search(
                KotlinReferencesSearchParameters(
                    elementToSearch = subject,
                    scope = access.restrict(scope()),
                    ignoreAccessScope = access.replacesNativeScope,
                    kotlinOptions = conventions.options,
                )
            )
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

/** The part of the project that can name a declaration. */
private sealed interface NativeAccessScope {
    val replacesNativeScope: Boolean

    fun restrict(scope: SearchScope): SearchScope

    /** The scope that the platform computes from the visibility of the declaration. */
    data object Native : NativeAccessScope {
        override val replacesNativeScope = false

        override fun restrict(scope: SearchScope): SearchScope = scope
    }

    /**
     * The platform ends the scope of a member of a local class, or of an anonymous object, at the function that
     * declares the class. A private function or property keeps such a class in its inferred type, so the rest of the
     * file can use the member too. No other file can, because the compiler gives a wider declaration a supertype.
     */
    class DeclaringFile(private val file: PsiFile) : NativeAccessScope {
        override val replacesNativeScope = true

        override fun restrict(scope: SearchScope): SearchScope = scope.intersectWith(LocalSearchScope(file))
    }

    companion object {
        fun of(subject: PsiElement): NativeAccessScope =
            if (subject is KtDeclaration && subject.containingClassOrObject != null && KtPsiUtil.isLocal(subject))
                DeclaringFile(subject.containingFile)
            else Native
    }
}

/** How native reference search finds the uses that do not name a Kotlin operator or a data class property. */
internal enum class NativeConventionSearch(val options: KotlinReferencesSearchOptions) {
    /** It follows the receiver type from declaration to declaration. The work has no limit in a large library. */
    FOLLOW_TYPES(KotlinReferencesSearchOptions.Empty),

    /** It reports the uses that name the subject. A reader that needs the others finds them itself. */
    NAMED_USES_ONLY(
        KotlinReferencesSearchOptions.Empty.copy(
            searchForComponentConventions = false,
            searchForOperatorConventions = false,
        )
    ),
}

/** The word index receives its scope restriction before enumeration and applies only syntax checks to a hit. */
internal class KotlinNameSearch(
    val name: Name,
    val scope: GlobalSearchScope,
    val restrict: (GlobalSearchScope) -> SearchScope = { it },
    val packages: KotlinNamePackages? = null,
    val eligible: (KtSimpleNameExpression) -> Boolean = { true },
    val reserve: () -> Boolean = { true },
)

/** Only a search with an auxiliary use for names outside the destination needs to visit an excluded file. */
internal class KotlinNamePackages(
    val constraint: SymbolDiscoveryPackageConstraint,
    val auxiliary: ((KtSimpleNameExpression) -> Boolean)?,
)

/**
 * Enumerates the Kotlin names selected by [query]. The word index selects candidate files before any PSI is read, and
 * only a name that the query admits reaches [process]. Native reference search filters candidates through resolution,
 * so it drops a name that the compiler cannot resolve; this enumeration keeps such a name for the caller.
 */
internal fun IntellijReadObservation.forEachKotlinName(
    project: Project,
    query: KotlinNameSearch,
    admission: NativeRelationScopeAdmission,
    process: (KtSimpleNameExpression) -> Boolean,
): Boolean =
    try {
        admission.check()
        val kotlin =
            admission.wrap(GlobalSearchScope.getScopeRestrictedByFileTypes(query.scope, KotlinFileType.INSTANCE))
        KotlinNameIndex(project, query, admission, this, process).read(query.restrict(kotlin))
    } catch (_: NativeRelationScopeStopped) {
        false
    }

private class KotlinNameIndex(
    private val project: Project,
    private val query: KotlinNameSearch,
    private val admission: NativeRelationScopeAdmission,
    private val observation: IntellijReadObservation,
    private val process: (KtSimpleNameExpression) -> Boolean,
) {
    private val helper = PsiSearchHelper.getInstance(project)
    private val word = query.name.asString()

    fun read(scope: SearchScope): Boolean {
        val packages = query.packages ?: return names(scope, query.eligible)
        return when (scope) {
            is GlobalSearchScope -> indexedFiles(scope, packages)
            is LocalSearchScope ->
                scope.scope
                    .map { it.containingFile }
                    .distinct()
                    .sortedBy { it.virtualFile?.path }
                    .all { file ->
                        readFile(file, scope.intersectWith(LocalSearchScope(file)), packages)
                    }
            else -> false
        }
    }

    /**
     * The word index has no stable delivery order. Keep only the next page of file paths, never unreserved selector
     * PSI. Finish the native query before reading a package or searching a file, and stop before the next page if a
     * reservation failed. The read action keeps the file universe fixed between pages.
     */
    private fun indexedFiles(scope: GlobalSearchScope, packages: KotlinNamePackages): Boolean {
        val manager = PsiManager.getInstance(project)
        var page = KotlinNameFilePage()
        while (true) {
            admission.check()
            if (!collectFiles(scope, page)) return false
            for (candidate in page.files) {
                admission.check()
                val file = manager.findFile(candidate) ?: return false
                if (!readFile(file, LocalSearchScope(file), packages)) return false
            }
            page = page.next() ?: return true
        }
    }

    private fun collectFiles(scope: GlobalSearchScope, page: KotlinNameFilePage): Boolean =
        observation.search(IntellijReadSearch.SCOPED_FILES) { search ->
            helper.processCandidateFilesForText(scope, UsageSearchContext.IN_CODE, true, word) { file ->
                search.callbackEntered()
                admission.check()
                page.offer(file)
                true
            }
        }

    private fun readFile(file: PsiFile, scope: SearchScope, packages: KotlinNamePackages): Boolean {
        admission.check()
        val membership = packages.constraint.admitPackage { file.relationPackageEvidence() }
        if (membership != IntellijRelationPackageAdmission.OUTSIDE_SCOPE) return names(scope, query.eligible)
        val auxiliary = packages.auxiliary ?: return true
        return names(scope) { site -> query.eligible(site) && auxiliary(site) }
    }

    private fun names(scope: SearchScope, eligible: (KtSimpleNameExpression) -> Boolean): Boolean {
        // The helper can visit several files at once. Reserve and append together, before sorting or any K2
        // analysis. Hold no lock while inspecting PSI or checking scope.
        val sites = mutableListOf<KtSimpleNameExpression>()
        val exhausted =
            observation.search(IntellijReadSearch.REFERENCES) { search ->
                ProgressManager.checkCanceled()
                helper.processElementsWithWord(
                    // The helper offers the occurrence's leaf and then each enclosing element.
                    { element, _ ->
                        if (element is KtSimpleNameExpression && element.getReferencedName() == word) {
                            search.callbackEntered()
                            admission.check()
                            return@processElementsWithWord sites.offerName(element, eligible, query.reserve)
                        }
                        true
                    },
                    scope,
                    word,
                    UsageSearchContext.IN_CODE,
                    true,
                )
            }
        return exhausted &&
            sites.sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset })).all { site
                ->
                observation.call(IntellijReadCall.REFERENCE_CALLBACK) {
                    ProgressManager.checkCanceled()
                    admission.check()
                    process(site)
                }
            }
    }
}

/** A full page has a successor only when a distinct later path was actually observed. */
internal class KotlinNameFilePage private constructor(private val after: String?) {
    constructor() : this(null)

    private val entries = TreeMap<String, VirtualFile>()
    private var hasMore = false

    val files: Collection<VirtualFile>
        get() = entries.values

    fun next(): KotlinNameFilePage? = if (hasMore) KotlinNameFilePage(entries.lastKey()) else null

    fun offer(file: VirtualFile) {
        val path = file.path
        if (after != null && path <= after) return
        synchronized(entries) {
            if (entries.size == FILE_PAGE_SIZE && path > entries.lastKey()) {
                hasMore = true
                return
            }
            entries[path] = file
            if (entries.size > FILE_PAGE_SIZE) {
                entries.pollLastEntry()
                hasMore = true
            }
        }
    }

    private companion object {
        const val FILE_PAGE_SIZE = 512
    }
}

private fun MutableList<KtSimpleNameExpression>.offerName(
    site: KtSimpleNameExpression,
    eligible: (KtSimpleNameExpression) -> Boolean,
    reserve: () -> Boolean,
): Boolean {
    if (!eligible(site)) return true
    return synchronized(this) { reserve() && add(site) }
}

/**
 * Each subtype at any depth. The name search of unread source needs them all, so it has no candidate limit. The result
 * is optional, because [process] cannot stop the search.
 */
@IgnorableReturnValue
internal fun IntellijReadObservation.forEachSubtype(
    subject: PsiElement,
    scope: GlobalSearchScope,
    process: (PsiElement) -> Unit,
): Boolean =
    search(IntellijReadSearch.DEFINITIONS) { search ->
        DefinitionsScopedSearch.search(subject, scope, true)
            .forEach(
                Processor { subtype ->
                    search.callbackEntered()
                    com.intellij.openapi.progress.ProgressManager.checkCanceled()
                    process(subtype)
                    true
                }
            )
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
