package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry

/**
 * The destructuring entries that can call the component function of [subject].
 *
 * The files of [files] and their syntax are the same for each component function, and so is the K2 target of each entry.
 * [calls] therefore keeps them between reads: only the first read parses each file and resolves its entries. Any other
 * read parses only a file with an entry that can call its subject. An entry that K2 proves to call another declaration
 * spends no work of the read. Each entry that enters the inventory still needs its own confirmation.
 */
internal class ComponentCallSearch(
    private val project: Project,
    private val syntax: ConventionSiteSyntax.Destructuring,
    private val files: GlobalSearchScope,
    private val subject: DeclarationPlace,
    private val projection: IntellijK2RelationProjection,
    private val calls: ComponentCallReuse,
) : ConventionSiteSearch {
    private val references = ConventionSiteReferences(syntax)

    override fun observe(reference: PsiReference) = references.observe(reference)

    override fun forEachSite(
        admission: NativeRelationScopeAdmission,
        collector: IntellijRelationCollector,
        observation: IntellijReadObservation,
        process: (PsiReference) -> Boolean,
    ): Boolean =
        try {
            files.conventionFiles(KotlinFileType.INSTANCE, admission, observation).all { file ->
                admission.check()
                when (val found = callsIn(file, admission, observation)) {
                    FileComponentCalls.Unreadable -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                    is FileComponentCalls.Found ->
                        found.calls
                            .filter { it.position == syntax.position && it.target.canBe(subject) }
                            .all { call ->
                                when (val entry = file.psi(observation)?.entryAt(call.entry)) {
                                    null -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                                    else -> references.process(entry, collector, process)
                                }
                            }
                }
            }
        } catch (_: NativeRelationScopeStopped) {
            false
        }

    private fun callsIn(
        file: VirtualFile,
        admission: NativeRelationScopeAdmission,
        observation: IntellijReadObservation,
    ): FileComponentCalls =
        when (val detached = projection.detach(file)) {
            IntellijDetachedRelationFile.Unsupported -> FileComponentCalls.Unreadable
            is IntellijDetachedRelationFile.Found ->
                calls.calls(detached.identity) {
                    observation.count(IntellijReadCounter.COMPONENT_CALL_FILES_READ)
                    when (val psi = file.psi(observation)) {
                        null -> FileComponentCalls.Unreadable
                        else -> FileComponentCalls.Found(psi.componentCalls(admission))
                    }
                }
        }

    private fun PsiFile.componentCalls(admission: NativeRelationScopeAdmission): List<ComponentCall> =
        conventionSites(admission) { it is KtDestructuringDeclarationEntry }
            .filterIsInstance<KtDestructuringDeclarationEntry>()
            .mapNotNull { entry ->
                admission.check()
                entry.calledPosition()?.let { position ->
                    ComponentCall(position, entry.textRange, projection.componentCallTarget(entry))
                }
            }

    private fun VirtualFile.psi(observation: IntellijReadObservation): PsiFile? =
        observation.call(IntellijReadCall.PSI_FIND_FILE) { PsiManager.getInstance(project).findFile(this) }

    private fun PsiFile.entryAt(range: TextRange): KtDestructuringDeclarationEntry? =
        PsiTreeUtil.findElementOfClassAtRange(
            this,
            range.startOffset,
            range.endOffset,
            KtDestructuringDeclarationEntry::class.java,
        )
}
