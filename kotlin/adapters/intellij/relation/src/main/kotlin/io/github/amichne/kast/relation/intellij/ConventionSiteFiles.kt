package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.search
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.kotlin.idea.KotlinFileType

/** The files of one language in this scope, in path order. A partial list stops the read. */
internal fun GlobalSearchScope.conventionFiles(
    type: FileType,
    admission: NativeRelationScopeAdmission,
    observation: IntellijReadObservation,
): List<VirtualFile> {
    val found = mutableListOf<VirtualFile>()
    val exhausted =
        observation.search(IntellijReadSearch.SCOPED_FILES) { search ->
            FileTypeIndex.processFiles(
                type,
                { file ->
                    search.callbackEntered()
                    admission.check()
                    found += file
                    true
                },
                admission.wrap(this),
            )
        }
    if (!exhausted) throw NativeRelationScopeStopped()
    return found.sortedBy(VirtualFile::getPath)
}

/**
 * The Kotlin files of this scope that the word index lists for one of [names], in path order. A partial list stops the
 * read.
 */
internal fun GlobalSearchScope.filesNaming(
    project: Project,
    names: List<String>,
    admission: NativeRelationScopeAdmission,
    observation: IntellijReadObservation,
): List<VirtualFile> {
    val found = ConcurrentHashMap.newKeySet<VirtualFile>()
    val kotlin = admission.wrap(GlobalSearchScope.getScopeRestrictedByFileTypes(this, KotlinFileType.INSTANCE))
    val helper = PsiSearchHelper.getInstance(project)
    val exhausted = names.all { name ->
        observation.search(IntellijReadSearch.SCOPED_FILES) { search ->
            helper.processCandidateFilesForText(kotlin, UsageSearchContext.IN_CODE, true, name) { file ->
                search.callbackEntered()
                admission.check()
                found += file
                true
            }
        }
    }
    if (!exhausted) throw NativeRelationScopeStopped()
    return found.sortedBy(VirtualFile::getPath)
}

/** Each element of this file that [admits] accepts, in source order. */
internal fun PsiFile.conventionSites(
    admission: NativeRelationScopeAdmission,
    admits: (PsiElement) -> Boolean,
): List<PsiElement> {
    val sites = mutableListOf<PsiElement>()
    PsiTreeUtil.processElements(this) { element ->
        ProgressManager.checkCanceled()
        admission.check()
        if (admits(element)) sites += element
        true
    }
    return sites
}
