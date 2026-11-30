@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RevalidatedRelationEndpoint
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.declarationLeafAt
import io.github.amichne.kast.workspace.intellij.read.localIdentityAdmitted
import io.github.amichne.kast.workspace.intellij.read.localIdentityRejected
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import java.nio.file.Path
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** Request-local exact lookup and K2 projection for relation subjects and endpoints. */
internal class IntellijK2RelationProjection(
    private val project: com.intellij.openapi.project.Project,
    private val workspaceRoot: CanonicalWorkspaceRoot,
    val observation: IntellijReadObservation = IntellijReadObservation.None,
    val workAllowance: WorkAllowance = defaultRelationCompilerTypeAllowance(),
) {
    fun callOwner(lexical: ContainingDeclaration): Refinement<ContainingDeclaration.Found, CallOwnershipFailure> =
        refineCallOwnership(lexical, observation)

    /**
     * Proof transition: `(CompiledRelationScope, RelationEndpoint) -> IntellijRelationSubjectLookup`.
     *
     * A found result establishes exact file/range/name PSI lookup plus identical K2 compiler evidence for the endpoint.
     * [IntellijRelationSubjectFailure] is the closed expected failure. Live VFS, PSI, and K2 values remain inside this
     * request-local adapter.
     */
    fun subject(
        scope: CompiledRelationScope,
        subject: RelationEndpoint,
    ): IntellijRelationSubjectLookup {
        val file = subjectFile(subject.file) ?: return rejected(IntellijRelationSubjectFailure.STALE_SELECTOR)
        if (!scope.nativeScope.contains(file)) {
            return rejected(IntellijRelationSubjectFailure.OUTSIDE_SCOPE)
        }
        val psiFile =
            observation.call(IntellijReadCall.PSI_FIND_FILE) { PsiManager.getInstance(project).findFile(file) }
                ?: return rejected(IntellijRelationSubjectFailure.STALE_SELECTOR)
        when (subject.constraints.packageName.admitPackage { psiFile.relationPackageEvidence() }) {
            IntellijRelationPackageAdmission.ADMITTED -> Unit
            IntellijRelationPackageAdmission.OUTSIDE_SCOPE ->
                return rejected(IntellijRelationSubjectFailure.OUTSIDE_SCOPE)
            IntellijRelationPackageAdmission.UNSUPPORTED ->
                return rejected(IntellijRelationSubjectFailure.UNSUPPORTED_SUBJECT)
        }
        val candidates =
            generateSequence(
                    observation.call(IntellijReadCall.PSI_FIND_ELEMENT) {
                        psiFile.declarationLeafAt(subject.range.startInclusive)
                    }
                ) {
                    it.parent
                }
                .filterIsInstance<PsiNamedElement>()
                .filter { it is KtNamedDeclaration || it is PsiMember }
                .filter { declaration ->
                    declaration.textRange?.startOffset == subject.range.startInclusive &&
                        declaration.textRange?.endOffset == subject.range.endExclusive &&
                        declaration.compilerDeclarationName() == subject.name.value
                }
                .toList()
        val declaration =
            when (candidates.size) {
                0 -> return rejected(IntellijRelationSubjectFailure.STALE_SELECTOR)
                1 -> candidates.single()
                else -> return rejected(IntellijRelationSubjectFailure.AMBIGUOUS_SUBJECT)
            }
        val evidence =
            when (val projection = project(declaration)) {
                is IntellijRelationDeclarationProjection.Projected -> projection.evidence
                IntellijRelationDeclarationProjection.Unsupported ->
                    return rejected(IntellijRelationSubjectFailure.COMPILER_IDENTITY_UNAVAILABLE)
            }
        return when (RevalidatedRelationEndpoint.validate(subject, evidence)) {
            is Refinement.Refined -> IntellijRelationSubjectLookup.Found(declaration, evidence, scope)
            is Refinement.Rejected -> rejected(IntellijRelationSubjectFailure.STALE_SELECTOR)
        }
    }

    private fun subjectFile(identity: SymbolDiscoveryFileIdentity): VirtualFile? =
        when (identity) {
            is SymbolDiscoveryFileIdentity.Workspace ->
                observation.call(IntellijReadCall.VFS_FIND_FILE) {
                    LocalFileSystem.getInstance().findFileByNioFile(Path.of(identity.path.value))
                }
            is SymbolDiscoveryFileIdentity.External ->
                observation.call(IntellijReadCall.VFS_FIND_FILE) {
                    VirtualFileManager.getInstance().findFileByUrl(identity.url.value)
                }
        }

    /**
     * Proof transition: `KtNamedDeclaration -> IntellijRelationDeclarationProjection`.
     *
     * A projected result establishes exact detached file/range/name/kind and overload-aware K2 identity. Unsupported
     * files, declarations, or local/unavailable compiler identities remain closed as
     * [IntellijRelationDeclarationProjection.Unsupported]. Live values remain local.
     */
    fun project(declaration: PsiNamedElement): IntellijRelationDeclarationProjection {
        val file = declaration.containingFile?.virtualFile ?: return IntellijRelationDeclarationProjection.Unsupported
        val detached =
            when (val result = detachRelationFile(file, workspaceRoot)) {
                is IntellijDetachedRelationFile.Found -> result.identity
                IntellijDetachedRelationFile.Unsupported -> return IntellijRelationDeclarationProjection.Unsupported
            }
        val projection =
            when (
                val result =
                    observation.observedAnalyze(declaration.kaModule(null)) {
                        nativeSymbol(declaration)
                            ?.compilerProjection(
                                this,
                                detached,
                                observation = observation,
                                workAllowance = workAllowance,
                            ) ?: IntellijCompilerProjectionResult.Unsupported
                    }
            ) {
                is IntellijCompilerProjectionResult.Projected -> result.projection
                is IntellijCompilerProjectionResult.LocalRejected -> {
                    observation.localIdentityRejected(result.failure)
                    return IntellijRelationDeclarationProjection.Unsupported
                }
                IntellijCompilerProjectionResult.Unsupported -> return IntellijRelationDeclarationProjection.Unsupported
            }
        val grounded = groundedProjection(declaration, detached, projection)
        if (
            projection.signature.declarationAddress
                is io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress.Local
        ) {
            when (grounded) {
                is IntellijRelationDeclarationProjection.Projected -> observation.localIdentityAdmitted()
                IntellijRelationDeclarationProjection.Unsupported ->
                    observation.localIdentityRejected(
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.SignatureUnavailable
                    )
            }
        }
        return grounded
    }

    /**
     * Proof transition: `IntellijRelationReferenceAdmission.Admitted -> IntellijK2TargetConfirmation`.
     *
     * Exact-symbol admission preserves compiler identity and exact declaration location. Class-construction admission
     * establishes in one K2 session that the call resolves to a constructor whose containing class has the selected
     * compiler identity and source file/range. Different and unproved targets remain finite non-admission states. Raw
     * PSI and K2 symbols remain request-local.
     */
    fun confirmTarget(admitted: IntellijRelationReferenceAdmission.Admitted): IntellijK2TargetConfirmation =
        when (admitted) {
            is IntellijRelationReferenceAdmission.Admitted.ExactSymbol ->
                confirmExactTarget(admitted.reference, admitted.endpoint)
            is IntellijRelationReferenceAdmission.Admitted.ClassConstruction ->
                confirmClassConstruction(admitted, workspaceRoot, observation, workAllowance)
        }

    fun confirmReferenceTarget(reference: KtReference, subject: RelationEndpoint): IntellijReferenceTargetResult {
        if (reference.isImportName()) return confirmImportedTarget(reference, subject)
        if (!reference.element.isConventionCallSite())
            return confirmResolvedTarget(reference, resolve(reference), subject)
        val targets = resolveConventionTargets(reference).map { confirmResolvedTarget(reference, it, subject) }
        return targets.firstOrNull { it is IntellijReferenceTargetResult.Confirmed }
            ?: if (targets.isEmpty() || IntellijReferenceTargetResult.Unresolved in targets)
                IntellijReferenceTargetResult.Unresolved
            else IntellijReferenceTargetResult.Different
    }

    private fun confirmResolvedTarget(
        reference: KtReference,
        resolved: IntellijK2ResolvedDeclaration,
        subject: RelationEndpoint,
    ): IntellijReferenceTargetResult {
        val declaration =
            when (resolved) {
                is IntellijK2ResolvedDeclaration.Found -> resolved.declaration
                IntellijK2ResolvedDeclaration.InvokeReceiver,
                is IntellijK2ResolvedDeclaration.FunctionInvocation,
                is IntellijK2ResolvedDeclaration.ParameterInvocation,
                is IntellijK2ResolvedDeclaration.SourceLess -> return IntellijReferenceTargetResult.Different
                is IntellijK2ResolvedDeclaration.Unsupported,
                IntellijK2ResolvedDeclaration.Unresolved -> return IntellijReferenceTargetResult.Unresolved
            }
        return when (val direct = confirmDeclaration(declaration, subject)) {
            IntellijReferenceTargetResult.Different ->
                confirmConstructedClassReference(reference, declaration, subject) ?: direct
            is IntellijReferenceTargetResult.Confirmed,
            IntellijReferenceTargetResult.Unresolved -> direct
        }
    }

    private fun confirmExactTarget(reference: KtReference, subject: RelationEndpoint): IntellijK2TargetConfirmation =
        when (confirmReferenceTarget(reference, subject)) {
            is IntellijReferenceTargetResult.Confirmed -> IntellijK2TargetConfirmation.EXACT_SUBJECT
            IntellijReferenceTargetResult.Different -> IntellijK2TargetConfirmation.DIFFERENT_SYMBOL
            IntellijReferenceTargetResult.Unresolved -> IntellijK2TargetConfirmation.UNRESOLVED
        }

    /**
     * Confirms the closed implementation, inheritance, or override meaning through K2 relation APIs; index enumeration
     * alone never admits a definition edge.
     */
    fun confirmDefinition(
        subject: PsiNamedElement,
        candidate: PsiNamedElement,
        relation: IntellijDefinitionRelation,
    ): IntellijK2DefinitionConfirmation =
        observation.observedAnalyze(candidate.kaModule(null)) {
            confirmDefinitionInSession(subject, candidate, relation)
        }

    private fun KaSession.confirmDefinitionInSession(
        subject: PsiNamedElement,
        candidate: PsiNamedElement,
        relation: IntellijDefinitionRelation,
    ): IntellijK2DefinitionConfirmation {
        val subjectSymbol = nativeSymbol(subject)
        val candidateSymbol = nativeSymbol(candidate)
        return when (relation) {
            IntellijDefinitionRelation.INHERITORS -> confirmInheritor(subjectSymbol, candidateSymbol)
            IntellijDefinitionRelation.OVERRIDES -> confirmOverride(subjectSymbol, candidateSymbol)
            IntellijDefinitionRelation.IMPLEMENTATIONS -> confirmImplementation(subjectSymbol, candidateSymbol)
            IntellijDefinitionRelation.SUPERS -> confirmSuper(subjectSymbol, candidateSymbol)
        }
    }

    private fun KaSession.confirmInheritor(
        parentSymbol: KaSymbol?,
        childSymbol: KaSymbol?,
    ): IntellijK2DefinitionConfirmation {
        val parent = parentSymbol as? KaClassSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
        val child = childSymbol as? KaClassSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
        return if (child.isDirectSubClassOf(parent)) confirmed() else different()
    }

    private fun KaSession.confirmOverride(
        parentSymbol: KaSymbol?,
        childSymbol: KaSymbol?,
    ): IntellijK2DefinitionConfirmation {
        val parent = parentSymbol as? KaCallableSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
        val child = childSymbol as? KaCallableSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
        return if (
            child.directlyOverriddenSymbols.any {
                it.compareIdentity(parent, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
            }
        )
            confirmed()
        else different()
    }

    private fun KaSession.confirmImplementation(
        subject: KaSymbol?,
        candidate: KaSymbol?,
    ): IntellijK2DefinitionConfirmation =
        when {
            subject is KaClassSymbol && candidate is KaClassSymbol ->
                if (candidate.modality != KaSymbolModality.ABSTRACT && candidate.isSubClassOf(subject)) confirmed()
                else different()
            subject is KaCallableSymbol && candidate is KaCallableSymbol ->
                if (
                    candidate.modality != KaSymbolModality.ABSTRACT &&
                        candidate.allOverriddenSymbols.any {
                            it.compareIdentity(subject, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
                        }
                )
                    confirmed()
                else different()
            else -> IntellijK2DefinitionConfirmation.UNSUPPORTED
        }

    private fun KaSession.confirmSuper(
        subject: KaSymbol?,
        candidate: KaSymbol?,
    ): IntellijK2DefinitionConfirmation =
        when {
            subject is KaCallableSymbol && candidate is KaCallableSymbol ->
                if (
                    subject.allOverriddenSymbols.any {
                        it.compareIdentity(candidate, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
                    }
                )
                    confirmed()
                else different()
            subject is KaClassSymbol && candidate is KaClassSymbol ->
                if (
                    transitiveSuperclasses(subject)?.any {
                        it.compareIdentity(candidate, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
                    } == true
                )
                    confirmed()
                else different()
            else -> IntellijK2DefinitionConfirmation.UNSUPPORTED
        }

    /** Resolves one Kotlin call/reference target to a source declaration through K2. */
    fun resolve(reference: KtReference): IntellijK2ResolvedDeclaration =
        observation
            .observedAnalyze(reference.element) {
                val symbol = reference.resolveToSymbol()
                if (symbol == null) {
                    val invocation = resolvedFunctionValueInvocation(reference)
                    if (invocation == null) {
                        IntellijInvokeCallRefinement.UNRESOLVED.observe(observation)
                        return@observedAnalyze IntellijK2ResolvedDeclaration.Unresolved
                    }
                    IntellijInvokeCallRefinement.CONFIRMED.observe(observation)
                    return@observedAnalyze functionValueInvocation(reference, invocation)
                }
                val parameterInvocation = resolvedParameterInvocation(reference, symbol)
                if (parameterInvocation != null) return@observedAnalyze parameterInvocation
                resolvedSymbolDeclaration(symbol, observation)
            }
            .observedResolutionBy(observation)

    /** Java resolution finds the declaration; K2 then proves its exact retained compiler identity. */
    fun confirmJavaReferenceTarget(reference: PsiReference, subject: RelationEndpoint): IntellijReferenceTargetResult {
        val declaration =
            reference.resolve()?.navigationElement as? PsiNamedElement
                ?: return IntellijReferenceTargetResult.Unresolved
        return when (val result = project(declaration)) {
            IntellijRelationDeclarationProjection.Unsupported -> IntellijReferenceTargetResult.Unresolved
            is IntellijRelationDeclarationProjection.Projected ->
                when (
                    val proof =
                        io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget.fromCompiler(
                            subject,
                            result.evidence,
                        )
                ) {
                    is Refinement.Refined -> IntellijReferenceTargetResult.Confirmed(proof.value)
                    is Refinement.Rejected -> IntellijReferenceTargetResult.Different
                }
        }
    }

    fun confirmJavaTarget(reference: PsiReference, subject: RelationEndpoint): IntellijK2TargetConfirmation =
        when (confirmJavaReferenceTarget(reference, subject)) {
            is IntellijReferenceTargetResult.Confirmed -> IntellijK2TargetConfirmation.EXACT_SUBJECT
            IntellijReferenceTargetResult.Different -> IntellijK2TargetConfirmation.DIFFERENT_SYMBOL
            IntellijReferenceTargetResult.Unresolved -> IntellijK2TargetConfirmation.UNRESOLVED
        }

    /** Detaches one request-local VFS value under the exact selector root. */
    fun detach(file: VirtualFile): IntellijDetachedRelationFile = detachRelationFile(file, workspaceRoot)
}

private fun confirmed() = IntellijK2DefinitionConfirmation.CONFIRMED

private fun different() = IntellijK2DefinitionConfirmation.DIFFERENT_RELATION

private fun rejected(reason: IntellijRelationSubjectFailure) = IntellijRelationSubjectLookup.Rejected(reason)

internal fun groundedProjection(
    declaration: PsiNamedElement,
    detached: SymbolDiscoveryFileIdentity,
    projection: IntellijCompilerProjection,
): IntellijRelationDeclarationProjection {
    val range = declaration.textRange ?: return IntellijRelationDeclarationProjection.Unsupported
    val evidence =
        when (
            val refined =
                CompilerGroundedSymbolEvidence.fromBoundary(
                    detached,
                    range.startOffset,
                    range.endOffset,
                    declaration.compilerDeclarationName(),
                    projection.qualifiedIdentity,
                    projection.kind,
                    projection.signature,
                )
        ) {
            is Refinement.Refined -> refined.value
            is Refinement.Rejected -> return IntellijRelationDeclarationProjection.Unsupported
        }
    return IntellijRelationDeclarationProjection.Projected(declaration, evidence)
}

private fun com.intellij.psi.PsiNamedElement.compilerDeclarationName(): String =
    name
        ?: if (this is org.jetbrains.kotlin.psi.KtObjectDeclaration && isObjectLiteral())
            io.github.amichne.kast.symbol.contract.ANONYMOUS_OBJECT_DECLARATION_NAME
        else ""
