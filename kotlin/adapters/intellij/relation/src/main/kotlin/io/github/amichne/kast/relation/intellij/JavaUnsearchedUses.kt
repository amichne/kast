package io.github.amichne.kast.relation.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.asJava.elements.KtLightMember
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.psi.KtCallableDeclaration

/**
 * Native reference search drops a Java name that does not resolve, such as `describe` in `holder.getLeaf().describe()`
 * when an annotation processor generates `getLeaf`. It also gives `Level.MID.weight()` to the body of `MID`, not to
 * `Level`, and a method that a class inherits twice to one of the two. This search visits each Java occurrence of the
 * subject's names. It admits those that [leavesOpen] reports, which confirmation names as unresolved and never as a
 * use, and those that name the subject through a constant, beside another method, through a compiled Kotlin facade or
 * through the facade of another module that compiles the same file.
 */
internal class JavaUnsearchedUses(private val subject: PsiNamedElement, meaning: RelationMeaning) {
    private val members: List<PsiMember> =
        when (meaning) {
            // A type use names a class, and a class name resolves without a receiver.
            RelationMeaning.TypeUses -> emptyList()
            RelationMeaning.References,
            is RelationMeaning.CallEdge,
            RelationMeaning.Implementations,
            RelationMeaning.Inheritors,
            RelationMeaning.Overrides,
            RelationMeaning.Supers -> subject.javaMembers()
        }
    private val known = hashSetOf<PsiElement>()

    fun observe(reference: PsiReference) {
        if (reference.element is PsiJavaCodeReferenceElement) known += reference.element
    }

    fun forEach(
        observation: IntellijReadObservation,
        scope: GlobalSearchScope,
        admission: NativeRelationScopeAdmission,
        collector: IntellijRelationCollector,
        process: (PsiReference) -> Boolean,
    ): Boolean =
        try {
            members
                .groupBy { it.usedName }
                .all { (name, named) ->
                    val work = SelectorWork(collector)
                    val sites =
                        if (name == null) JavaNameSites.None else observation.javaNames(name, scope, admission, work)
                    work.finish(sites.exhausted) &&
                        sites.found.sortedWith(SITE_ORDER).all { site ->
                            ProgressManager.checkCanceled()
                            admission.check()
                            val candidate =
                                named.leavesOpen(site) ||
                                    named.holdsMethodThroughConstant(site) ||
                                    named.holdsMergedMethod(site) ||
                                    named.holdsPartMethod(site) ||
                                    named.holdsMemberOfAnotherFacade(site)
                            !candidate || process(site)
                        }
                }
        } catch (_: NativeRelationScopeStopped) {
            false
        }

    /** Names are collected before any of them is resolved, because the index can visit several files at once. */
    private fun IntellijReadObservation.javaNames(
        name: String,
        scope: GlobalSearchScope,
        admission: NativeRelationScopeAdmission,
        work: SelectorWork,
    ): JavaNameSites {
        val helper = PsiSearchHelper.getInstance(subject.project)
        val java = GlobalSearchScope.getScopeRestrictedByFileTypes(scope, JavaFileType.INSTANCE)
        val found = linkedSetOf<PsiJavaCodeReferenceElement>()
        val exhausted =
            search(IntellijReadSearch.REFERENCES) { search ->
                helper.processElementsWithWord(
                    { element, _ ->
                        when (val site = element.javaNameSite(name)) {
                            null -> true
                            in known -> true
                            else -> {
                                search.callbackEntered()
                                admission.check()
                                synchronized(found) { site in found || work.reserve() && found.add(site) }
                            }
                        }
                    },
                    admission.wrap(java).intersectWith(subject.namedScope()),
                    name,
                    UsageSearchContext.IN_CODE,
                    true,
                )
            }
        return JavaNameSites(found, exhausted)
    }
}

private fun List<PsiMember>.holdsMethodThroughConstant(site: PsiReference): Boolean {
    val method = site.methodThroughConstant()
    return method != null && method in this
}

/** A site whose value has no known class stays a candidate, so that confirmation can leave it open. */
private fun List<PsiMember>.holdsMergedMethod(site: PsiReference): Boolean =
    when (val merged = site.javaMergedMethods()) {
        JavaMergedMethods.Unproven -> true
        is JavaMergedMethods.Proven -> merged.methods.any { it in this }
    }

/** Native search starts at the light methods of the subject, and the platform gives none to a multi-file facade. */
private fun List<PsiMember>.holdsPartMethod(site: PsiJavaCodeReferenceElement): Boolean =
    site
        .multiResolve(false)
        .mapNotNull { it.element as? KtLightMethod }
        .any { it in this && (it.kotlinOrigin as? KtCallableDeclaration)?.isInCompiledFacade() == true }

/**
 * The platform reads a file once for each module that compiles it, and makes a separate facade class from each reading.
 * Native search starts at the members of one of them. Java in another module resolves to a member of the other, which
 * has the same place in the source and is not equal.
 */
private fun List<PsiMember>.holdsMemberOfAnotherFacade(site: PsiJavaCodeReferenceElement): Boolean {
    val used = site.resolve()
    val origin = (used as? KtLightMember<*>)?.kotlinOrigin
    return origin != null && used !in this && any { (it as? KtLightMember<*>)?.kotlinOrigin?.isAt(origin) == true }
}

/** Whether both are the same place in the same file, also when the platform read the file more than once. */
internal fun PsiElement.isAt(other: PsiElement): Boolean =
    textRange == other.textRange && containingFile.virtualFile == other.containingFile.virtualFile

private class JavaNameSites(val found: Set<PsiJavaCodeReferenceElement>, val exhausted: Boolean) {
    companion object {
        val None = JavaNameSites(emptySet(), exhausted = true)
    }
}

/** `Owner::new` holds the name of the class in its qualifier, and the whole reference selects the constructor. */
private fun PsiElement.javaNameSite(name: String): PsiJavaCodeReferenceElement? {
    val site = (this as? PsiJavaCodeReferenceElement)?.takeIf { it.referenceName == name }
    if (site == null) return null
    val construction = site.parent as? PsiMethodReferenceExpression
    return if (construction != null && construction.isConstructor && construction.qualifier === site) construction
    else site
}

private val SITE_ORDER =
    compareBy<PsiJavaCodeReferenceElement>({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset })
