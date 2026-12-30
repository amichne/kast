package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.ExactRevalidationLocator
import io.github.amichne.kast.symbol.contract.ExactRevalidationRejection
import io.github.amichne.kast.symbol.contract.ExactRevalidationTextIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import java.nio.file.Path
import java.security.MessageDigest

/** Request-local capture deduplicates file reads; no platform object is retained in its entries. */
class IntellijExactRevalidationCapture
private constructor(
    private val model: WorkspaceSearchScopeModel,
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
    private val workAllowance: WorkAllowance,
    private val limits: io.github.amichne.kast.kernel.ReadLimits = io.github.amichne.kast.kernel.ReadLimits.Default,
) {
    internal val executionWorkAllowance: WorkAllowance
        get() = workAllowance

    constructor(
        model: WorkspaceSearchScopeModel,
        observation: IntellijReadObservation = IntellijReadObservation.None,
        workLimit: Long = 256,
        limits: io.github.amichne.kast.kernel.ReadLimits = io.github.amichne.kast.kernel.ReadLimits.Default,
    ) : this(
        model,
        observation,
        WorkAllowance.Bounded(
            when (val limit = WorkUnitLimit.parse(workLimit)) {
                is Refinement.Refined -> limit.value
                is Refinement.Rejected -> error("Exact capture needs positive work authority")
            }
        ),
        limits,
    )

    constructor(
        model: WorkspaceSearchScopeModel,
        observation: IntellijReadObservation,
        resources: ResourceBudget,
        limits: io.github.amichne.kast.kernel.ReadLimits,
    ) : this(model, observation, resources.workAllowance, limits)

    private data class Capture(val owner: ModelOwnedSourceRoot, val identity: ExactRevalidationTextIdentity)

    private val entries = mutableMapOf<SymbolDiscoveryFileIdentity, Refinement<Capture, ExactRevalidationRejection>>()
    private var work = 0L
    val chargedWork: Long
        get() = work

    internal fun capture(file: SymbolDiscoveryFileIdentity, psi: PsiFile) {
        if (entries.containsKey(file)) return
        val result =
            try {
                read(file, psi)
            } catch (cancelled: com.intellij.openapi.progress.ProcessCanceledException) {
                throw cancelled
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: java.io.IOException) {
                reject(ExactRevalidationRejection.CAPTURE_UNAVAILABLE)
            } catch (failure: IllegalStateException) {
                observation.unexpected(
                    io.github.amichne.kast.workspace.intellij.read.IntellijReadUnexpectedFailure.capture(
                        io.github.amichne.kast.workspace.intellij.read.IntellijReadStage.EXACT_REFINEMENT,
                        failure,
                        limits,
                    )
                )
                reject(ExactRevalidationRejection.CAPTURE_UNAVAILABLE)
            }
        if (workAllowance == WorkAllowance.Unlimited || entries.size < MAX_FILES) entries[file] = result
        if (result is Refinement.Rejected) observation.count(IntellijReadCounter.REVALIDATION_CAPTURE_REJECTED)
    }

    fun locator(selector: SymbolSelector): Refinement<ExactRevalidationLocator, ExactRevalidationRejection> =
        when (val captured = entries[selector.file]) {
            null -> Refinement.Rejected(ExactRevalidationRejection.CAPTURE_UNAVAILABLE)
            is Refinement.Rejected -> captured
            is Refinement.Refined ->
                ExactRevalidationLocator.capture(selector, captured.value.owner, captured.value.identity)
        }

    internal fun check(
        locator: ExactRevalidationLocator,
        psi: PsiFile,
        policy: io.github.amichne.kast.symbol.contract.ExactRevalidationPolicy =
            io.github.amichne.kast.symbol.contract.ExactRevalidationPolicy.ORIGINAL_DOCUMENT,
        maximumWork: WorkAllowance = workAllowance,
    ): Refinement<Unit, ExactRevalidationRejection> =
        when (val current = read(locator.evidence.file, psi, maximumWork)) {
            is Refinement.Rejected -> current
            is Refinement.Refined ->
                when (val admitted = locator.admitContent(current.value.owner, current.value.identity, policy)) {
                    is Refinement.Rejected -> admitted
                    is Refinement.Refined -> {
                        entries[locator.evidence.file] = current
                        admitted
                    }
                }
        }

    private fun read(
        file: SymbolDiscoveryFileIdentity,
        psi: PsiFile,
        maximumWork: WorkAllowance = workAllowance,
    ): Refinement<Capture, ExactRevalidationRejection> {
        if (workAllowance != WorkAllowance.Unlimited && entries.size >= MAX_FILES)
            return reject(ExactRevalidationRejection.CAPACITY)
        val owner =
            when (val ownership = owningSource(file)) {
                is Refinement.Refined -> ownership.value
                is Refinement.Rejected -> return ownership
            }
        return readContent(owner, psi, maximumWork)
    }

    private fun owningSource(
        file: SymbolDiscoveryFileIdentity
    ): Refinement<ModelOwnedSourceRoot, ExactRevalidationRejection> {
        if (file !is SymbolDiscoveryFileIdentity.Workspace)
            return reject(ExactRevalidationRejection.UNSUPPORTED_DECLARATION)
        val path = Path.of(file.path.value)
        val owners = model.sourceRoots.filter { path.startsWith(Path.of(it.sourceRoot.value)) }
        // Several projects can compile one folder. The model has a fixed order, so each capture takes the same owner.
        if (owners.distinctBy { it.sourceRoot }.size != 1) return reject(ExactRevalidationRejection.OWNER_MISMATCH)
        val owner = owners.first()
        return if (owner.provenance == WorkspaceSourceRootProvenance.AUTHORED) Refinement.Refined(owner)
        else reject(ExactRevalidationRejection.UNSUPPORTED_DECLARATION)
    }

    private fun readContent(
        owner: ModelOwnedSourceRoot,
        psi: PsiFile,
        maximumWork: WorkAllowance,
    ): Refinement<Capture, ExactRevalidationRejection> {
        val virtual = psi.virtualFile ?: return reject(ExactRevalidationRejection.DECLARATION_MISSING)
        val documents = FileDocumentManager.getInstance()
        val document = documents.getCachedDocument(virtual)
        if (documents.isFileModified(virtual)) return reject(ExactRevalidationRejection.CONTENT_UNCOMMITTED)
        if (document != null && !PsiDocumentManager.getInstance(psi.project).isCommitted(document))
            return reject(ExactRevalidationRejection.CONTENT_UNCOMMITTED)
        val size =
            when (val admitted = admitContentSize(virtual.length, psi.textLength, document, maximumWork)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        val bytes =
            when (val read = readChargedBytes(virtual, size)) {
                is ExactSavedBytesRead.Read -> read.bytes
                is ExactSavedBytesRead.Rejected -> return reject(read.reason)
            }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        observation.count(IntellijReadCounter.REVALIDATION_FILES_HASHED)
        observation.count(IntellijReadCounter.REVALIDATION_BYTES_HASHED, amount = bytes.size)
        // Charset overload converts BOM/newlines without mutating VirtualFile charset metadata.
        val saved = LoadTextUtil.getTextByBinaryPresentation(bytes, virtual.charset)
        when (val matched = admitExactSavedPsiText(saved, psi.text, document?.immutableCharSequence)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return matched
        }
        return when (val identity = ExactRevalidationTextIdentity.parse(hash)) {
            is Refinement.Refined -> Refinement.Refined(Capture(owner, identity.value))
            is Refinement.Rejected -> identity
        }
    }

    private fun admitContentSize(
        size: Long,
        psiLength: Int,
        document: Document?,
        maximumWork: WorkAllowance,
    ): Refinement<Int, ExactRevalidationRejection> {
        if (size < 0 || size > Int.MAX_VALUE) return reject(ExactRevalidationRejection.CAPACITY)
        if (workAllowance != WorkAllowance.Unlimited && size > MAX_FILE_BYTES)
            return reject(ExactRevalidationRejection.CAPACITY)
        if (workAllowance != WorkAllowance.Unlimited && psiLength > MAX_FILE_BYTES)
            return reject(ExactRevalidationRejection.CAPACITY)
        if (workAllowance != WorkAllowance.Unlimited && document != null && document.textLength > MAX_FILE_BYTES)
            return reject(ExactRevalidationRejection.CAPACITY)
        // Reserve the one-byte EOF probe; charge only actual consumed bytes.
        val maximumCost = 1 + (size + CHUNK_BYTES) / CHUNK_BYTES
        if (!workAllowance.permits(work + maximumCost) || !maximumWork.permits(maximumCost))
            return reject(ExactRevalidationRejection.WORK_LIMIT_REACHED)
        return Refinement.Refined(size.toInt())
    }

    private fun readChargedBytes(virtual: VirtualFile, size: Int): ExactSavedBytesRead {
        work++
        observation.count(IntellijReadCounter.REVALIDATION_WORK_CHARGED)
        var consumedBytes = 0
        return virtual.inputStream.use { stream ->
            readExactSavedBytes(
                stream,
                size,
                bytesRead = { count ->
                    val previousUnits = (consumedBytes + CHUNK_BYTES - 1) / CHUNK_BYTES
                    consumedBytes += count
                    val charged = (consumedBytes + CHUNK_BYTES - 1) / CHUNK_BYTES - previousUnits
                    work += charged
                    if (charged > 0) observation.count(IntellijReadCounter.REVALIDATION_WORK_CHARGED, amount = charged)
                },
                cancellationCheck = ProgressManager::checkCanceled,
            )
        }
    }

    companion object {
        const val MAX_FILES = 64
        const val MAX_FILE_BYTES = 1024 * 1024
        const val CHUNK_BYTES = 4096
    }
}

private fun reject(reason: ExactRevalidationRejection): Refinement.Rejected<ExactRevalidationRejection> =
    Refinement.Rejected(reason)
