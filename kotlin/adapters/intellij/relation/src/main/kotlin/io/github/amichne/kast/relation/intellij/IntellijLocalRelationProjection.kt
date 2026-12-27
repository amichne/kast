@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddress
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddressFailure
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.compilerKind
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.LocalCompilerDeclaration
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol

internal fun KaSymbol.localRelationProjection(
    session: KaSession,
    admittedFile: SymbolDiscoveryFileIdentity?,
    depth: Int,
    observation: IntellijReadObservation,
    workAllowance: WorkAllowance,
): IntellijCompilerProjectionResult {
    val declaration =
        when (val supported = LocalCompilerDeclaration.of(this)) {
            is Refinement.Refined -> supported.value
            is Refinement.Rejected -> return IntellijCompilerProjectionResult.LocalRejected(supported.failure)
        }
    when (val proof = declaration.localRelationCompilerTypeProof(workAllowance)) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return IntellijCompilerProjectionResult.LocalRejected(proof.failure)
    }
    val file =
        when (val restored = localRelationFile(admittedFile)) {
            is Refinement.Refined -> restored.value
            is Refinement.Rejected -> return IntellijCompilerProjectionResult.LocalRejected(restored.failure)
        }
    val address =
        when (
            val admitted =
                declaration.localRelationDeclarationAddress(
                    session = session,
                    file = file,
                    depth = depth,
                    workAllowance = workAllowance,
                ) { owner, ownerDepth ->
                    owner.localRelationOwnerSignature(session, file, ownerDepth, observation, workAllowance)
                }
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return IntellijCompilerProjectionResult.LocalRejected(admitted.failure)
        }
    return when (val projection = projected(declaration.kind.compilerKind(), null, declaration.signature(address))) {
        is IntellijCompilerProjectionResult.Projected -> projection
        is IntellijCompilerProjectionResult.LocalRejected,
        IntellijCompilerProjectionResult.Unsupported ->
            IntellijCompilerProjectionResult.LocalRejected(LocalDeclarationProjectionFailure.SignatureUnavailable)
    }
}

private fun KaSymbol.localRelationFile(
    admittedFile: SymbolDiscoveryFileIdentity?
): Refinement<SymbolDiscoveryFileIdentity, LocalDeclarationProjectionFailure> {
    val virtual =
        psi?.containingFile?.virtualFile
            ?: return Refinement.Rejected(LocalDeclarationProjectionFailure.SourceUnavailable)
    if (admittedFile != null) return Refinement.Refined(admittedFile)
    val path = virtual.fileSystem.protocol.takeIf { it == "file" }?.let { virtual.path }
    return when (
        val parsed =
            LocalDeclarationAddress.restoreFile(if (path != null) "workspace" else "external", path ?: virtual.url)
    ) {
        is Refinement.Refined -> parsed
        is Refinement.Rejected ->
            Refinement.Rejected(
                LocalDeclarationProjectionFailure.InvalidAddress(LocalDeclarationAddressFailure.INVALID_FILE)
            )
    }
}
