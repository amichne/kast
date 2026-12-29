package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiUtilCore
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteCount
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryElapsedNanoseconds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualifications
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTimings
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWorkCount
import io.github.amichne.kast.symbol.intellij.discovery.CompiledFunctions
import io.github.amichne.kast.symbol.intellij.discovery.compiledFunctions
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration

internal class IntellijSupplementalDiscoveryQuery(
    private val project: Project,
    private val environmentState: () -> IntellijDiscoveryEnvironmentState,
    private val clock: IntellijDiscoveryNanoClock = SystemIntellijDiscoveryNanoClock,
    private val limits: ReadLimits = ReadLimits.Default,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
) {
    /**
     * Proof transition: `CompiledIntellijSearchScope + SymbolDiscoveryRequest -> IntellijNativeDiscoveryExecution`.
     *
     * Establishes bounded location or indexed-text evidence under one compiled scope and semantic authority. Expected
     * partial coverage remains a closed discovery qualification. Live PSI, VFS, and search helpers remain
     * request-local.
     */
    fun discover(
        compiledScope: CompiledIntellijSearchScope,
        request: SymbolDiscoveryRequest,
        allowance: IntellijDeclarationDiscoveryAllowance = IntellijDeclarationDiscoveryAllowance(request),
    ): IntellijNativeDiscoveryExecution {
        val collector = SupplementalCollector(request, environmentState, clock)
        when (val target = request.target) {
            is SymbolDiscoveryTarget.All,
            is SymbolDiscoveryTarget.Name ->
                return IntellijNativeDiscoveryExecution.Rejected(IntellijNativeDiscoveryRejection.INTERNAL_INVARIANT)
            is SymbolDiscoveryTarget.Location -> {
                val file =
                    project.findPsiFile(
                        request.scope.lease.workspaceRoot.value,
                        target.file.value,
                        compiledScope.nativeScope,
                    ) ?: return collector.unsupported()
                collectLocation(file = file, offset = target.offset.value, request = request, collector = collector)
            }
            is SymbolDiscoveryTarget.LibraryFunction ->
                collectLibraryFunctions(
                    compiled = compiledFunctions(project, target.member, compiledScope.nativeScope),
                    request = request,
                    collector = collector,
                )
            is SymbolDiscoveryTarget.TextDeclarations ->
                return discoverTextDeclarations(compiledScope, request, allowance, target)
            is SymbolDiscoveryTarget.Text -> {
                val _ =
                    collectTextDiscoveryOccurrences(
                        workLimit = request.budget.resources.workAllowance,
                        limits = limits,
                        observe = collector::observe,
                        qualify = collector::qualify,
                        process = { accept ->
                            PsiSearchHelper.getInstance(project)
                                .processElementsWithWord(
                                    { element, offset -> accept(element, offset) },
                                    compiledScope.nativeScope,
                                    target.pattern.value,
                                    UsageSearchContext.ANY,
                                    true,
                                )
                        },
                        project = { element, offset -> collector.acceptText(element, offset, target.pattern.value) },
                    )
            }
        }
        return collector.finish()
    }

    private fun collectLibraryFunctions(
        compiled: CompiledFunctions,
        request: SymbolDiscoveryRequest,
        collector: SupplementalCollector,
    ) =
        when (compiled) {
            is CompiledFunctions.Declared ->
                for (function in compiled.functions) {
                    if (!collector.accept(function.candidate(request, SymbolDiscoveryKind.SYMBOL))) break
                }
            CompiledFunctions.InTwoLanguages -> collector.qualify(SymbolDiscoveryQualification.UNSUPPORTED_ITEM)
        }

    private fun collectLocation(
        file: PsiFile,
        offset: Int,
        request: SymbolDiscoveryRequest,
        collector: SupplementalCollector,
    ) {
        if (file is PsiJavaFile) {
            if (!collector.observe()) return
            val location = file.javaDeclarationAt(offset)
            if (!collector.observe()) return
            when (location) {
                is IntellijJavaLocation.Found -> {
                    val kind =
                        if (location.kind == CompilerSymbolKind.CLASSLIKE) SymbolDiscoveryKind.CLASS
                        else SymbolDiscoveryKind.SYMBOL
                    val _ = collector.accept(location.declaration.candidate(request, kind))
                }
                IntellijJavaLocation.OutsideDeclaration -> Unit
                IntellijJavaLocation.Unsupported -> collector.qualify(SymbolDiscoveryQualification.UNSUPPORTED_ITEM)
            }
        } else {
            val _ =
                file.declarationAt(offset)?.let { declaration ->
                    collector.accept(declaration.candidate(request, declaration.discoveryKind()))
                }
        }
    }

    private fun discoverTextDeclarations(
        scope: CompiledIntellijSearchScope,
        request: SymbolDiscoveryRequest,
        allowance: IntellijDeclarationDiscoveryAllowance,
        target: SymbolDiscoveryTarget.TextDeclarations,
    ): IntellijNativeDiscoveryExecution =
        IntellijTextDeclarationDiscoveryQuery(environmentState, clock, limits, observation).discover(
            scope,
            request,
            allowance,
        ) { accept ->
            PsiSearchHelper.getInstance(project)
                .processElementsWithWord(
                    { element, offset -> accept(element, offset) },
                    scope.nativeScope,
                    target.word.value,
                    UsageSearchContext.ANY,
                    true,
                    false,
                )
        }

    private fun Project.findPsiFile(
        workspaceRoot: String,
        relativePath: String,
        scope: GlobalSearchScope,
    ): PsiFile? {
        val path = Path.of(workspaceRoot).resolve(relativePath).normalize()
        val virtualFile = LocalFileSystem.getInstance().findFileByNioFile(path) ?: return null
        if (!scope.contains(virtualFile)) return null
        return PsiManager.getInstance(this).findFile(virtualFile)
    }
}

internal class SupplementalCollector(
    private val request: SymbolDiscoveryRequest,
    private val environmentState: () -> IntellijDiscoveryEnvironmentState,
    private val clock: IntellijDiscoveryNanoClock,
    private val nativeWork: Boolean = false,
) {
    private val startedAt = clock.now()
    private val candidates = linkedSetOf<SymbolDiscoveryCandidate>()
    private val ownerIdentities = hashSetOf<SymbolDiscoveryCandidateIdentity>()
    private val qualifications = linkedSetOf<SymbolDiscoveryQualification>()
    private var encodedBytes = 0L
    private var workUnits = 0L
    private var halted = false
    private var textTimings: SymbolDiscoveryTimings? = null

    fun accept(candidate: Refinement<SymbolDiscoveryCandidate, *>): Boolean =
        when (candidate) {
            is Refinement.Refined -> accept(candidate.value)
            is Refinement.Rejected -> {
                qualifications += SymbolDiscoveryQualification.UNSUPPORTED_ITEM
                true
            }
        }

    fun acceptText(
        element: PsiElement,
        offsetInElement: Int,
        query: String,
    ): Boolean {
        if (!observe()) return false
        val file = PsiUtilCore.getVirtualFile(element.containingFile) ?: return true
        val start = element.textRange.startOffset + offsetInElement
        return accept(
            SymbolDiscoveryCandidate.fromBoundary(
                SymbolDiscoveryKind.TEXT,
                query,
                request.scope.lease,
                file.nioPath(),
                file.url,
                start,
                start + query.length,
            )
        )
    }

    fun containsOwner(candidate: SymbolDiscoveryCandidate): Boolean = candidate.identity in ownerIdentities

    private fun accept(candidate: SymbolDiscoveryCandidate): Boolean {
        if (!observe()) return false
        if (containsOwner(candidate)) return true
        if (!nativeWork && !request.budget.resources.hasWorkCapacity(workUnits)) {
            qualifications += SymbolDiscoveryQualification.WORK_LIMIT_REACHED
            halted = true
            return false
        }
        if (!nativeWork) workUnits += 1L
        if (!request.budget.resources.hasResultCapacity(candidates.size)) {
            qualifications += SymbolDiscoveryQualification.RESULT_LIMIT_REACHED
            halted = true
            return false
        }
        val candidateBytes = candidate.projectedUtf8Size().value
        if (!request.budget.permitsReturnedBytes(encodedBytes + candidateBytes)) {
            qualifications += SymbolDiscoveryQualification.BYTE_LIMIT_REACHED
            halted = true
            return false
        }
        candidates += candidate
        ownerIdentities += candidate.identity
        encodedBytes += candidateBytes
        return true
    }

    fun observe(): Boolean {
        ProgressManager.checkCanceled()
        if (halted) return false
        when (environmentState()) {
            IntellijDiscoveryEnvironmentState.READY -> Unit
            IntellijDiscoveryEnvironmentState.DUMB -> {
                qualifications += SymbolDiscoveryQualification.DUMB_MODE_TRANSITION
                halted = true
            }
            IntellijDiscoveryEnvironmentState.DISPOSED -> {
                qualifications += SymbolDiscoveryQualification.PROVIDER_FAILURE
                halted = true
            }
        }
        if (request.elapsedExpired(clock.now() - startedAt)) {
            qualifications += SymbolDiscoveryQualification.TIME_LIMIT_REACHED
            halted = true
        }
        return !halted
    }

    fun recordTextTimings(nativeNanoseconds: Long, projectionNanoseconds: Long) {
        textTimings =
            SymbolDiscoveryTimings(
                nativeNanoseconds.coerceAtLeast(0).elapsedCount(),
                projectionNanoseconds.coerceAtLeast(0).elapsedCount(),
            )
    }

    fun recordNativeWork(count: Long) {
        check(nativeWork && count >= 0)
        workUnits = count
    }

    fun qualify(qualification: SymbolDiscoveryQualification) {
        qualifications += qualification
    }

    fun unsupported(): IntellijNativeDiscoveryExecution {
        qualifications += SymbolDiscoveryQualification.UNSUPPORTED_ITEM
        return finish()
    }

    fun finish(): IntellijNativeDiscoveryExecution {
        val ordered = candidates.sorted()
        val batch =
            when (
                val created =
                    SymbolDiscoveryBatch.create(
                        request,
                        ordered,
                        encodedBytes.byteCount(),
                        workUnits.workCount(),
                        textTimings
                            ?: SymbolDiscoveryTimings(
                                (clock.now() - startedAt).coerceAtLeast(0L).elapsedCount(),
                                0L.elapsedCount(),
                            ),
                        if (nativeWork)
                            io.github.amichne.kast.symbol.contract.SymbolDiscoveryMeasurements(
                                examinedLeaves = workUnits.workCount()
                            )
                        else io.github.amichne.kast.symbol.contract.SymbolDiscoveryMeasurements(),
                    )
            ) {
                is Refinement.Refined -> created.value
                is Refinement.Rejected ->
                    return IntellijNativeDiscoveryExecution.Rejected(
                        IntellijNativeDiscoveryRejection.INTERNAL_INVARIANT
                    )
            }
        val outcome =
            if (qualifications.isEmpty()) {
                SymbolDiscoveryOutcome.Complete(batch)
            } else {
                val admitted = SymbolDiscoveryQualifications.from(qualifications)
                val values =
                    (admitted as? Refinement.Refined)?.value
                        ?: return IntellijNativeDiscoveryExecution.Rejected(
                            IntellijNativeDiscoveryRejection.INTERNAL_INVARIANT
                        )
                SymbolDiscoveryOutcome.Qualified(batch, values)
            }
        return IntellijNativeDiscoveryExecution.Produced(outcome)
    }
}

/** Type and ordinary value parameters are syntax inside their owning supported declaration. */
internal fun PsiFile.declarationAt(offset: Int): KtNamedDeclaration? =
    generateSequence(findElementAt(offset)) { it.parent }
        .takeWhile { it !is PsiFile }
        .filterIsInstance<KtNamedDeclaration>()
        .firstOrNull { it.discoveryCompilerKind() != null }

private fun PsiNamedElement.candidate(
    request: SymbolDiscoveryRequest,
    kind: SymbolDiscoveryKind,
): Refinement<SymbolDiscoveryCandidate, *> {
    val file = containingFile?.virtualFile ?: return Refinement.Rejected(Unit)
    return SymbolDiscoveryCandidate.fromBoundary(
        kind,
        name.orEmpty(),
        request.scope.lease,
        file.nioPath(),
        file.url,
        textRange.startOffset,
    )
}

private fun KtNamedDeclaration.discoveryKind(): SymbolDiscoveryKind =
    when (this) {
        is KtClassOrObject -> SymbolDiscoveryKind.CLASS
        else -> SymbolDiscoveryKind.SYMBOL
    }

/** A file in an archive has no path of its own, also when the archive is below the workspace root. */
private fun VirtualFile.nioPath(): Path? =
    when (val path = nativePath(this)) {
        is IntellijVirtualFilePath.Absolute -> path.value
        IntellijVirtualFilePath.Relative,
        IntellijVirtualFilePath.Unavailable -> null
    }

private fun Long.byteCount(): SymbolDiscoveryByteCount =
    (SymbolDiscoveryByteCount.parse(this) as Refinement.Refined).value

private fun Long.workCount(): SymbolDiscoveryWorkCount =
    (SymbolDiscoveryWorkCount.parse(this) as Refinement.Refined).value

private fun Long.elapsedCount(): SymbolDiscoveryElapsedNanoseconds =
    (SymbolDiscoveryElapsedNanoseconds.parse(this) as Refinement.Refined).value
