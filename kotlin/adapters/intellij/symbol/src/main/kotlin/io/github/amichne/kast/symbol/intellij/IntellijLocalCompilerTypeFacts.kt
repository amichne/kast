package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.workspace.intellij.read.LocalCompilerDeclaration

private const val MAX_LOCAL_COMPILER_TYPE_PARAMETERS = 256

internal fun LocalCompilerDeclaration.localDeclarationCompilerTypeProof(
    workAllowance: WorkAllowance = defaultLocalCompilerTypeAllowance()
): Refinement<Unit, LocalDeclarationProjectionFailure> {
    if (workAllowance is WorkAllowance.Bounded && typeParameterCount > MAX_LOCAL_COMPILER_TYPE_PARAMETERS)
        return Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached)
    return localCompilerTypeProof(types, workAllowance).asLocalDeclarationTypeProof()
}

internal fun LocalCompilerTypeProof.asLocalDeclarationTypeProof(): Refinement<Unit, LocalDeclarationProjectionFailure> =
    when (this) {
        LocalCompilerTypeProof.ADMITTED -> Refinement.Refined(Unit)
        LocalCompilerTypeProof.ERROR_TYPE -> Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerTypeError)
        LocalCompilerTypeProof.WORK_LIMIT_REACHED ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached)
        LocalCompilerTypeProof.UNSUPPORTED_TYPE ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerTypeUnsupported)
    }
