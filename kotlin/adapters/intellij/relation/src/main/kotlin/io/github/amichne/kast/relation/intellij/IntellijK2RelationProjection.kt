@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RevalidatedRelationEndpoint
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.DeclarationOverload
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.JavaMemberIdentity
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.declarationLeafAt
import io.github.amichne.kast.workspace.intellij.read.declarationOverload
import io.github.amichne.kast.workspace.intellij.read.javaMemberIdentity
import io.github.amichne.kast.workspace.intellij.read.localIdentityAdmitted
import io.github.amichne.kast.workspace.intellij.read.localIdentityRejected
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtProperty

/** Request-local exact lookup and K2 projection for relation subjects and endpoints. */
internal class IntellijK2RelationProjection(
    private val project: com.intellij.openapi.project.Project,
    private val workspaceRoot: CanonicalWorkspaceRoot,
    val limits: ReadLimits,
    val observation: IntellijReadObservation = IntellijReadObservation.None,
    val workAllowance: WorkAllowance = defaultRelationCompilerTypeAllowance(),
    val unread: UnreadSources = UnreadSources.None,
    val counterparts: TargetCounterparts = TargetCounterparts.None,
) {
    /** The same reads, where a reference to one of [counterparts] is also a reference to [subject]. */
    fun sharing(subject: PsiNamedElement, counterparts: SubjectCounterparts): IntellijK2RelationProjection =
        when (val projected = if (counterparts.searched.isEmpty()) null else project(subject)) {
            null,
            IntellijRelationDeclarationProjection.Unsupported -> this
            is IntellijRelationDeclarationProjection.Projected ->
                IntellijK2RelationProjection(
                    project = project,
                    workspaceRoot = workspaceRoot,
                    limits = limits,
                    observation = observation,
                    workAllowance = workAllowance,
                    unread = unread,
                    counterparts = TargetCounterparts.Of(counterparts.searched.toSet(), projected.evidence),
                )
        }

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
        val file =
            observation.relationSubjectFile(subject.file)
                ?: return rejected(IntellijRelationSubjectFailure.STALE_SELECTOR)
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
            when (val result = detachRelationFile(project, file, workspaceRoot)) {
                is IntellijDetachedRelationFile.Found -> result.identity
                IntellijDetachedRelationFile.Unsupported -> return IntellijRelationDeclarationProjection.Unsupported
            }
        val (result, overload) =
            observation.observedAnalyze(declaration.kaModule(null)) {
                val projected =
                    when (val member = javaMemberIdentity(declaration)) {
                        is JavaMemberIdentity.Proven ->
                            projected(member.kind, member.qualifiedIdentity, Refinement.Refined(member.signature))
                        JavaMemberIdentity.Unavailable -> IntellijCompilerProjectionResult.Unsupported
                        JavaMemberIdentity.OfSymbol ->
                            nativeSymbol(declaration)
                                ?.compilerProjection(
                                    this,
                                    detached,
                                    observation = observation,
                                    workAllowance = workAllowance,
                                ) ?: IntellijCompilerProjectionResult.Unsupported
                    }
                projected to declarationOverload(declaration, detached)
            }
        val projection =
            when (result) {
                is IntellijCompilerProjectionResult.Projected -> result.projection
                is IntellijCompilerProjectionResult.LocalRejected -> {
                    observation.localIdentityRejected(result.failure)
                    return IntellijRelationDeclarationProjection.Unsupported
                }
                IntellijCompilerProjectionResult.Unsupported -> return IntellijRelationDeclarationProjection.Unsupported
            }
        val grounded = groundedProjection(declaration, detached, projection, overload)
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
                confirmClassConstruction(admitted, workspaceRoot, observation, workAllowance, counterparts)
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
        resolveKotlinTarget(reference, plan.endpoint).unlessOpen(reference, plan, observation)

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
        if (site.isOperatorWithoutCall()) return IntellijReferenceTargetResult.Different
        if (!site.isConventionCallSite()) return confirmOrdinaryTarget(reference, subject)
        return confirmConventionTarget(reference, subject)
    }

    private fun confirmOrdinaryTarget(
        reference: KtReference,
        subject: RelationEndpoint,
    ): IntellijReferenceTargetResult {
        val named = confirmConstructingAlias(reference, subject)
        if (named is IntellijReferenceTargetResult.Confirmed) return named
        val resolved = resolve(reference)
        return when {
            resolved == IntellijK2ResolvedDeclaration.Unresolved && reference.callsWithoutInvoke(observation) ->
                IntellijReferenceTargetResult.Different
            resolved is IntellijK2ResolvedDeclaration.Unsupported && reference.callsFunctionTypeInvoke(observation) ->
                IntellijReferenceTargetResult.Different
            else -> confirmResolvedTarget(reference, resolved, subject)
        }
    }

    private fun confirmConventionTarget(
        reference: KtReference,
        subject: RelationEndpoint,
    ): IntellijReferenceTargetResult {
        val targets = resolveConventionTargets(reference).map { confirmResolvedTarget(reference, it, subject) }
        return targets.firstOrNull { it is IntellijReferenceTargetResult.Confirmed }
            ?: if (targets.isEmpty() || IntellijReferenceTargetResult.Unresolved in targets)
                IntellijReferenceTargetResult.Unresolved
            else IntellijReferenceTargetResult.Different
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
                    ?: confirmMergedMember(reference, subject)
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
                IntellijDefinitionRelation.RUNNABLE_IMPLEMENTATIONS,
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

    /** Detaches one request-local VFS value under the exact selector root. */
    fun detach(file: VirtualFile): IntellijDetachedRelationFile = detachRelationFile(project, file, workspaceRoot)
}

private fun rejected(reason: IntellijRelationSubjectFailure) = IntellijRelationSubjectLookup.Rejected(reason)

internal fun groundedProjection(
    declaration: PsiNamedElement,
    detached: SymbolDiscoveryFileIdentity,
    projection: IntellijCompilerProjection,
    overload: DeclarationOverload,
): IntellijRelationDeclarationProjection {
    val range = declaration.textRange ?: return IntellijRelationDeclarationProjection.Unsupported
    val evidence =
        when (
            val refined =
                CompilerGroundedSymbolEvidence.fromBoundary(
                    file = detached,
                    rawStartInclusive = range.startOffset,
                    rawEndExclusive = range.endOffset,
                    rawName = declaration.compilerDeclarationName(),
                    rawQualifiedIdentity = projection.qualifiedIdentity,
                    kind = projection.kind,
                    signature = projection.signature,
                    overload = overload,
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
