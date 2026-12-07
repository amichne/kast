@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddress
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddressFailure
import io.github.amichne.kast.symbol.contract.LocalDeclarationKind
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.fromCanonicalSignature
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.namedLocalCompilerOwner
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation

internal fun KaSymbol.localAddress(
    session: KaSession,
    observation: IntellijReadObservation,
    file: SymbolDiscoveryFileIdentity,
    depth: Int,
    workAllowance: WorkAllowance,
): Refinement<LocalDeclarationAddress, LocalDeclarationProjectionFailure> {
    val declaration = psi ?: return Refinement.Rejected(LocalDeclarationProjectionFailure.SourceUnavailable)
    val range = declaration.textRange ?: return Refinement.Rejected(LocalDeclarationProjectionFailure.SourceUnavailable)
    val owner =
        when (val admitted = localCompilerOwner(session, declaration, workAllowance)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return admitted
        }
    val signature =
        when (val projected = owner.symbol.localOwnerSignature(session, observation, file, depth + 1, workAllowance)) {
            is Refinement.Refined -> projected.value
            is Refinement.Rejected -> return projected
        }
    return createLocalCompilerAddress(file, range, declaration, owner.psi, signature, workAllowance)
}

private data class LocalCompilerOwner(val symbol: KaSymbol, val psi: PsiElement)

private fun KaSymbol.localCompilerOwner(
    session: KaSession,
    declaration: PsiElement,
    workAllowance: WorkAllowance,
): Refinement<LocalCompilerOwner, LocalDeclarationProjectionFailure> {
    val owner =
        when (val selected = namedLocalCompilerOwner(session, workAllowance)) {
            is Refinement.Refined -> selected.value
            is Refinement.Rejected -> return selected
        }
    val ownerPsi = owner.psi ?: return Refinement.Rejected(LocalDeclarationProjectionFailure.OwnerUnavailable)
    if (ownerPsi.containingFile != declaration.containingFile)
        return Refinement.Rejected(
            LocalDeclarationProjectionFailure.InvalidAddress(LocalDeclarationAddressFailure.INVALID_FILE)
        )
    if (owner.location != KaSymbolLocation.LOCAL) {
        when (val proof = owner.localOwnerCompilerTypeProof(workAllowance).asLocalDeclarationTypeProof()) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return proof
        }
    }
    return Refinement.Refined(LocalCompilerOwner(owner, ownerPsi))
}

private fun KaSymbol.createLocalCompilerAddress(
    file: SymbolDiscoveryFileIdentity,
    range: TextRange,
    declaration: PsiElement,
    owner: PsiElement,
    signature: CanonicalCompilerSignature,
    workAllowance: WorkAllowance,
): Refinement<LocalDeclarationAddress, LocalDeclarationProjectionFailure> {
    val ownerRange = owner.textRange ?: return Refinement.Rejected(LocalDeclarationProjectionFailure.OwnerUnavailable)
    val lexical =
        when (val admitted = localDeclarationLexicalOwners(declaration, owner, workAllowance)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return admitted
        }
    val kind =
        when (this) {
            is KaAnonymousObjectSymbol -> LocalDeclarationKind.ANONYMOUS_OBJECT
            is KaNamedFunctionSymbol -> LocalDeclarationKind.FUNCTION
            is KaLocalVariableSymbol,
            is KaKotlinPropertySymbol -> LocalDeclarationKind.PROPERTY
            else -> return Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerOwnerUnavailable)
        }
    return LocalDeclarationAddress.create(
            file,
            kind,
            when (val parsed = range.localCompilerRange(LocalDeclarationProjectionFailure.SourceUnavailable)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return parsed
            },
            CompilerSymbolIdentity.fromCanonicalSignature(signature),
            when (val parsed = ownerRange.localCompilerRange(LocalDeclarationProjectionFailure.OwnerUnavailable)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return parsed
            },
            lexical,
        )
        .mapLocalCompilerAddress()
}

private fun TextRange.localCompilerRange(
    failure: LocalDeclarationProjectionFailure
): Refinement<ExactDeclarationTextRange, LocalDeclarationProjectionFailure> {
    return when (val parsed = ExactDeclarationTextRange.parse(startOffset, endOffset)) {
        is Refinement.Refined -> parsed
        is Refinement.Rejected -> Refinement.Rejected(failure)
    }
}

private fun Refinement<LocalDeclarationAddress, LocalDeclarationAddressFailure>.mapLocalCompilerAddress():
    Refinement<LocalDeclarationAddress, LocalDeclarationProjectionFailure> =
    when (this) {
        is Refinement.Refined -> this
        is Refinement.Rejected ->
            Refinement.Rejected(
                if (failure == LocalDeclarationAddressFailure.OWNER_DEPTH_EXCEEDED)
                    LocalDeclarationProjectionFailure.OwnerDepthExceeded
                else LocalDeclarationProjectionFailure.InvalidAddress(failure)
            )
    }

private fun KaSymbol.localOwnerSignature(
    session: KaSession,
    observation: IntellijReadObservation,
    file: SymbolDiscoveryFileIdentity,
    depth: Int,
    workAllowance: WorkAllowance,
): Refinement<CanonicalCompilerSignature, LocalDeclarationProjectionFailure> =
    when (val result = toCompilerProjection(session, observation, file, depth, workAllowance)) {
        is IntellijCompilerSymbolProjectionResult.Projected -> Refinement.Refined(result.projection.signature)
        is IntellijCompilerSymbolProjectionResult.Rejected ->
            Refinement.Rejected(
                if (result.reason == IntellijSymbolSelectorRejection.WORK_LIMIT_REACHED)
                    LocalDeclarationProjectionFailure.WorkLimitReached
                else LocalDeclarationProjectionFailure.CompilerOwnerUnavailable
            )
    }
