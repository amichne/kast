@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import io.github.amichne.kast.workspace.intellij.read.declarationOverload
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol

internal fun confirmClassConstruction(
    admitted: IntellijRelationReferenceAdmission.Admitted.ClassConstruction,
    workspaceRoot: CanonicalWorkspaceRoot,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance,
    counterparts: TargetCounterparts = TargetCounterparts.None,
): IntellijK2TargetConfirmation =
    observation.observedAnalyze(admitted.reference.element) {
        // A module that cannot see the class can still construct a counterpart of it.
        if (admitted.selectedClass.canBeAnalysed() && nativeSymbol(admitted.selectedClass) !is KaClassSymbol)
            return@observedAnalyze unresolvedConstruction(IntellijReadTermination.K2_UNRESOLVED_SYMBOL, observation)
        val resolved =
            admitted.reference.resolveToSymbol()
                ?: return@observedAnalyze unresolvedConstruction(
                    IntellijReadTermination.K2_UNRESOLVED_SYMBOL,
                    observation,
                )
        val constructor =
            (resolved as? KaConstructorSymbol)?.let { declaredConstructor(it) }
                ?: return@observedAnalyze IntellijK2TargetConfirmation.DIFFERENT_SYMBOL
        val owner =
            constructor.containingSymbol as? KaClassSymbol
                ?: return@observedAnalyze unresolvedConstruction(
                    IntellijReadTermination.K2_CALLABLE_CONTAINER_UNSUPPORTED,
                    observation,
                )
        when (val proven = constructorEvidence(owner, workspaceRoot, workAllowance, counterparts)) {
            is ConstructorEvidence.Unresolved -> unresolvedConstruction(proven.reason, observation)
            is ConstructorEvidence.Proven -> counterparts.confirmOwner(admitted.endpoint, proven)
        }
    }

private fun TargetCounterparts.confirmOwner(
    subject: RelationEndpoint,
    owner: ConstructorEvidence.Proven,
): IntellijK2TargetConfirmation =
    when (confirm(subject, owner.declaration, owner.evidence)) {
        is Refinement.Refined -> IntellijK2TargetConfirmation.EXACT_SUBJECT
        is Refinement.Rejected -> IntellijK2TargetConfirmation.DIFFERENT_SYMBOL
    }

/**
 * The constructor that a class declares. The compiler resolves a call or reference through a typealias, such as
 * `Alias(1)` or `::Alias`, to a typealiased copy of it; every other constructor is its own declaration.
 */
internal fun KaSession.declaredConstructor(symbol: KaConstructorSymbol): KaConstructorSymbol =
    symbol.originalConstructorIfTypeAliased ?: symbol

private fun unresolvedConstruction(
    reason: IntellijReadTermination,
    observation: IntellijReadObservation,
): IntellijK2TargetConfirmation {
    observation.terminated(reason)
    return IntellijK2TargetConfirmation.UNRESOLVED
}

private sealed interface ConstructorEvidence {
    data class Proven(val declaration: PsiNamedElement, val evidence: CompilerGroundedSymbolEvidence) :
        ConstructorEvidence

    data class Unresolved(val reason: IntellijReadTermination) : ConstructorEvidence
}

private fun KaSession.constructorEvidence(
    owner: KaClassSymbol,
    workspaceRoot: CanonicalWorkspaceRoot,
    workAllowance: WorkAllowance,
    counterparts: TargetCounterparts,
): ConstructorEvidence {
    val anchor = owner.psi ?: return ConstructorEvidence.Unresolved(IntellijReadTermination.K2_SYMBOL_WITHOUT_PSI)
    val declaration =
        anchor as? PsiNamedElement ?: return ConstructorEvidence.Unresolved(IntellijReadTermination.K2_NON_KOTLIN_PSI)
    // The class of a typealias can be in a library, which gives no evidence of its own here.
    val shared = counterparts.evidence(declaration)
    if (shared != null) return ConstructorEvidence.Proven(declaration, shared)
    val file =
        declaration.containingFile?.virtualFile
            ?: return ConstructorEvidence.Unresolved(IntellijReadTermination.DISCOVERY_SOURCE_UNAVAILABLE)
    val detached =
        when (val result = detachRelationFile(file, workspaceRoot)) {
            is IntellijDetachedRelationFile.Found -> result.identity
            IntellijDetachedRelationFile.Unsupported ->
                return ConstructorEvidence.Unresolved(IntellijReadTermination.DISCOVERY_SOURCE_UNAVAILABLE)
        }
    val compiler =
        when (val projected = owner.compilerProjection(this, detached, workAllowance = workAllowance)) {
            is IntellijCompilerProjectionResult.Projected -> projected.projection
            is IntellijCompilerProjectionResult.LocalRejected ->
                return ConstructorEvidence.Unresolved(
                    when (projected.failure) {
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.WorkLimitReached,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.OwnerDepthExceeded ->
                            IntellijReadTermination.WORK_LIMIT
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.CompilerTypeError,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
                            .CompilerTypeUnsupported,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.UnsupportedDeclaration,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.SignatureUnavailable,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.SourceUnavailable,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.OwnerUnavailable,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
                            .CompilerOwnerUnavailable,
                        io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
                            .LexicalAncestryUnavailable,
                        is io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure.InvalidAddress ->
                            IntellijReadTermination.EXACT_REFINEMENT_UNAVAILABLE
                    }
                )
            IntellijCompilerProjectionResult.Unsupported ->
                return ConstructorEvidence.Unresolved(IntellijReadTermination.EXACT_REFINEMENT_UNAVAILABLE)
        }
    val evidence =
        when (val result = groundedProjection(declaration, detached, compiler, declarationOverload(declaration))) {
            is IntellijRelationDeclarationProjection.Projected -> result.evidence
            IntellijRelationDeclarationProjection.Unsupported ->
                return ConstructorEvidence.Unresolved(IntellijReadTermination.EXACT_REFINEMENT_UNAVAILABLE)
        }
    return ConstructorEvidence.Proven(declaration, evidence)
}
