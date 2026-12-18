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
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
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
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo
import org.jetbrains.kotlin.idea.references.KtInvokeFunctionReference
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty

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
                confirmExactTarget(admitted.reference, admitted.plan)
            is IntellijRelationReferenceAdmission.Admitted.ClassConstruction ->
                confirmClassConstruction(admitted, workspaceRoot, observation, workAllowance)
        }

    /** A local name in `value()` reads the binding. Only a caller or callee question needs its invoke target. */
    fun confirmReferenceTarget(
        reference: KtReference,
        plan: IntellijRelationPlan.References,
    ): IntellijReferenceTargetResult {
        val property = plan.subject
        if (property is KtProperty && property.isLocal && reference.element is KtNameReferenceExpression) {
            return when (confirmLocalBindingReference(reference, property, observation)) {
                LocalBindingReferenceConfirmation.EXACT_BINDING -> confirmDeclaration(property, plan.endpoint)
                LocalBindingReferenceConfirmation.OTHER_BINDING -> IntellijReferenceTargetResult.Different
                LocalBindingReferenceConfirmation.UNRESOLVED -> IntellijReferenceTargetResult.Unresolved
            }
        }
        return confirmKotlinTarget(reference, plan)
    }

    private fun confirmKotlinTarget(reference: KtReference, plan: IntellijRelationPlan.References) =
        resolveKotlinTarget(reference, plan.endpoint).checkMemberReceiver(reference, plan.subject, observation)

    private fun resolveKotlinTarget(reference: KtReference, subject: RelationEndpoint): IntellijReferenceTargetResult {
        if (reference.namesDeclarationSet()) return confirmDeclarationSetTarget(reference, subject)
        val site = reference.element
        if (site is KtNameReferenceExpression && site.canUsePropertySyntax()) {
            when (val property = javaPropertySite(site)) {
                is JavaPropertySite.Accessed -> return confirmJavaAccessors(reference, property.use, subject)
                JavaPropertySite.NotJavaProperty,
                JavaPropertySite.Unresolved -> Unit
            }
        }
        // An operator that calls no function, such as `a == null`, names no declaration.
        if (site is KtOperationReferenceExpression && !site.callsFunction()) {
            return IntellijReferenceTargetResult.Different
        }
        if (!reference.element.isConventionCallSite()) {
            val resolved = resolve(reference)
            if (resolved == IntellijK2ResolvedDeclaration.Unresolved && reference.callsWithoutInvoke())
                return IntellijReferenceTargetResult.Different
            return confirmResolvedTarget(reference, resolved, subject)
        }
        val targets = resolveConventionTargets(reference).map { confirmResolvedTarget(reference, it, subject) }
        return targets.firstOrNull { it is IntellijReferenceTargetResult.Confirmed }
            ?: if (targets.isEmpty() || IntellijReferenceTargetResult.Unresolved in targets)
                IntellijReferenceTargetResult.Unresolved
            else IntellijReferenceTargetResult.Different
    }

    /**
     * An invoke reference without a target belongs to a call that the compiler may still resolve to an ordinary
     * function. That call invokes nothing, so its invoke reference names no declaration. A call that does not resolve
     * keeps the reference unresolved.
     */
    private fun KtReference.callsWithoutInvoke(): Boolean {
        if (this !is KtInvokeFunctionReference) return false
        val call = element as? KtCallExpression ?: return false
        return observation.observedAnalyze(call) { call.resolveToCall() is KaSuccessCallInfo }
    }

    /** A property site names the subject when the subject is one of the accessors that [use] calls. */
    private fun confirmJavaAccessors(
        reference: KtReference,
        use: JavaAccessorUse,
        subject: RelationEndpoint,
    ): IntellijReferenceTargetResult {
        val targets =
            use.roles.map { confirmResolvedTarget(reference, javaAccessorDeclaration(reference, it), subject) }
        return targets.firstOrNull { it is IntellijReferenceTargetResult.Confirmed }
            ?: if (IntellijReferenceTargetResult.Unresolved in targets) IntellijReferenceTargetResult.Unresolved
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
                is IntellijK2ResolvedDeclaration.Unsupported -> return confirmGeneratedCompanion(reference, subject)
                IntellijK2ResolvedDeclaration.Unresolved -> return IntellijReferenceTargetResult.Unresolved
            }
        return when (val direct = confirmDeclaration(declaration, subject)) {
            IntellijReferenceTargetResult.Different ->
                confirmConstructedClassReference(reference, declaration, subject)
                    ?: confirmCompanionNameReference(reference, declaration, subject)
                    ?: direct
            is IntellijReferenceTargetResult.Confirmed,
            IntellijReferenceTargetResult.Unresolved -> direct
        }
    }

    private fun confirmExactTarget(
        reference: KtReference,
        plan: IntellijRelationPlan.References,
    ): IntellijK2TargetConfirmation =
        when (confirmKotlinTarget(reference, plan)) {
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
    ): IntellijK2DefinitionConfirmation {
        // The session opens on the derived side. Its module depends on the other side's module; the reverse may not
        // hold.
        val derived =
            when (relation) {
                IntellijDefinitionRelation.SUPERS -> subject
                IntellijDefinitionRelation.IMPLEMENTATIONS,
                IntellijDefinitionRelation.INHERITORS,
                IntellijDefinitionRelation.OVERRIDES -> candidate
            }
        return observation.observedAnalyze(derived.kaModule(null)) {
            confirmDefinitionInSession(subject, candidate, relation, workAllowance)
        }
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
                ?: return confirmJavaDeclarationSetTarget(reference, subject)
        return when (val direct = confirmJavaDeclaration(declaration, subject)) {
            IntellijReferenceTargetResult.Different ->
                if (subject.kind != CompilerSymbolKind.CONSTRUCTOR) direct
                else confirmJavaConstruction(reference, subject) ?: direct
            is IntellijReferenceTargetResult.Confirmed,
            IntellijReferenceTargetResult.Unresolved -> direct
        }
    }

    /** A Java `new` names its class. Its constructor comes from Java call resolution, and a failed call stays open. */
    private fun confirmJavaConstruction(
        reference: PsiReference,
        subject: RelationEndpoint,
    ): IntellijReferenceTargetResult? =
        when (val construction = reference.javaConstruction()) {
            IntellijJavaConstruction.NotConstruction -> null
            IntellijJavaConstruction.Unresolved -> IntellijReferenceTargetResult.Unresolved
            is IntellijJavaConstruction.Called -> confirmJavaDeclaration(construction.constructor, subject)
        }

    private fun confirmJavaDeclaration(
        declaration: PsiNamedElement,
        subject: RelationEndpoint,
    ): IntellijReferenceTargetResult =
        when (val result = project(declaration)) {
            IntellijRelationDeclarationProjection.Unsupported -> IntellijReferenceTargetResult.Unresolved
            is IntellijRelationDeclarationProjection.Projected ->
                when (
                    val proof =
                        io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget.fromCompiler(
                            subject,
                            result.evidence,
                        )
                ) {
                    is Refinement.Refined ->
                        IntellijReferenceTargetResult.Confirmed(proof.value, IntellijReferenceNaming.DECLARATION)
                    is Refinement.Rejected -> IntellijReferenceTargetResult.Different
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
