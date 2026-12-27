package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.workspace.intellij.read.LocalCompilerDeclaration

private const val MAX_LOCAL_RELATION_TYPE_PARAMETERS = 256

internal fun LocalCompilerDeclaration.localRelationCompilerTypeProof(
    workAllowance: WorkAllowance = defaultRelationCompilerTypeAllowance()
): Refinement<Unit, LocalDeclarationProjectionFailure> {
    if (workAllowance is WorkAllowance.Bounded && typeParameterCount > MAX_LOCAL_RELATION_TYPE_PARAMETERS)
        return Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached)
    return nativeCompilerTypeProof(types, workAllowance).asLocalRelationTypeProof()
}

internal fun NativeCompilerTypeProof.asLocalRelationTypeProof(): Refinement<Unit, LocalDeclarationProjectionFailure> =
    when (this) {
        NativeCompilerTypeProof.ADMITTED -> Refinement.Refined(Unit)
        NativeCompilerTypeProof.ERROR_TYPE -> Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerTypeError)
        NativeCompilerTypeProof.WORK_LIMIT_REACHED ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached)
        NativeCompilerTypeProof.UNSUPPORTED_TYPE ->
            Refinement.Rejected(LocalDeclarationProjectionFailure.CompilerTypeUnsupported)
    }
