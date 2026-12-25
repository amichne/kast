package io.github.amichne.kast.source.intellij

import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure

internal enum class SourceCompilerEvidenceFailure {
    UNAVAILABLE,
    WORK_LIMIT_REACHED,
}

internal fun LocalDeclarationProjectionFailure.sourceEvidenceFailure(): SourceCompilerEvidenceFailure =
    when (this) {
        LocalDeclarationProjectionFailure.WorkLimitReached,
        LocalDeclarationProjectionFailure.OwnerDepthExceeded -> SourceCompilerEvidenceFailure.WORK_LIMIT_REACHED
        LocalDeclarationProjectionFailure.CompilerTypeError,
        LocalDeclarationProjectionFailure.CompilerTypeUnsupported,
        LocalDeclarationProjectionFailure.UnsupportedDeclaration,
        LocalDeclarationProjectionFailure.SignatureUnavailable,
        LocalDeclarationProjectionFailure.SourceUnavailable,
        LocalDeclarationProjectionFailure.OwnerUnavailable,
        LocalDeclarationProjectionFailure.CompilerOwnerUnavailable,
        LocalDeclarationProjectionFailure.LexicalAncestryUnavailable,
        is LocalDeclarationProjectionFailure.InvalidAddress -> SourceCompilerEvidenceFailure.UNAVAILABLE
    }
