package io.github.amichne.kast.source.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.workspace.intellij.read.LocalCompilerDeclaration

private const val MAX_LOCAL_SOURCE_TYPE_PARAMETERS = 256

internal fun LocalCompilerDeclaration.localSourceCompilerTypeProof(
    workAllowance: WorkAllowance = defaultLocalSourceCompilerTypeAllowance()
): Refinement<Unit, LocalDeclarationProjectionFailure> {
    if (workAllowance is WorkAllowance.Bounded && typeParameterCount > MAX_LOCAL_SOURCE_TYPE_PARAMETERS)
        return Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached)
    return localCompilerTypeProof(types, workAllowance).asLocalSourceTypeProof()
}

internal fun LocalCompilerTypeProof.asLocalSourceTypeProof(): Refinement<Unit, LocalDeclarationProjectionFailure> =
    when (this) {
        LocalCompilerTypeProof.ADMITTED -> Refinement.Refined(Unit)
        LocalCompilerTypeProof.ERROR_TYPE -> Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerTypeError)
        LocalCompilerTypeProof.WORK_LIMIT_REACHED ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached)
        LocalCompilerTypeProof.UNSUPPORTED_TYPE ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerTypeUnsupported)
    }
