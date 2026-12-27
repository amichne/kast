package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

private const val MAX_COMPILER_SYMBOL_IDENTITY_LENGTH = 4096
private const val SYMBOL_SELECTOR_FINGERPRINT_HEX_LENGTH = 64

enum class CompilerSymbolIdentityFailure {
    BLANK,
    TOO_LONG,
    CONTROL_CHARACTER,
}

/** Bounded, detached identity projected from one compiler symbol. */
@JvmInline
value class CompilerSymbolIdentity private constructor(val value: String) {
    companion object {
        /**
         * Proof transition: `String -> Refinement<CompilerSymbolIdentity, CompilerSymbolIdentityFailure>`.
         *
         * Establishes a non-blank, bounded serialized compiler identity without control characters.
         * [CompilerSymbolIdentityFailure] is the closed expected failure. Native compiler adapters must canonicalize
         * and hash raw compiler signatures before parsing their serialized identity.
         */
        fun parse(raw: String): Refinement<CompilerSymbolIdentity, CompilerSymbolIdentityFailure> =
            when {
                raw.isBlank() -> Refinement.Rejected(CompilerSymbolIdentityFailure.BLANK)
                raw.length > MAX_COMPILER_SYMBOL_IDENTITY_LENGTH ->
                    Refinement.Rejected(CompilerSymbolIdentityFailure.TOO_LONG)
                raw.any(Char::isISOControl) -> Refinement.Rejected(CompilerSymbolIdentityFailure.CONTROL_CHARACTER)
                else -> Refinement.Refined(CompilerSymbolIdentity(raw))
            }
    }
}

/** Closed compiler declaration families exposed by internal exact resolution. */
enum class CompilerSymbolKind {
    CLASSLIKE,
    CONSTRUCTOR,
    ENUM_ENTRY,
    FUNCTION,
    PROPERTY,
    TYPE_ALIAS,
}

enum class CompilerGroundedSymbolEvidenceFailure {
    INVALID_RANGE,
    INVALID_NAME,
    INVALID_QUALIFIED_IDENTITY,
    QUALIFIED_IDENTITY_MISMATCH,
    SIGNATURE_KIND_MISMATCH,
    COMPILER_IDENTITY_MISMATCH,
    LOCAL_ADDRESS_MISMATCH,
}

/** Detached evidence created only after one native declaration resolves to a compiler symbol. */
@ConsistentCopyVisibility
data class CompilerGroundedSymbolEvidence
private constructor(
    val file: SymbolDiscoveryFileIdentity,
    val range: ExactDeclarationTextRange,
    val name: SymbolDiscoveryCandidateName,
    val qualifiedIdentity: ExactDeclarationQualifiedIdentity,
    val kind: CompilerSymbolKind,
    val signature: CanonicalCompilerSignature,
    val compilerIdentity: CompilerSymbolIdentity,
) {
    companion object {
        /** Preserves already compiler-grounded facts while dropping the request-local read capability. */
        fun fromSelector(selector: SymbolSelector): CompilerGroundedSymbolEvidence =
            CompilerGroundedSymbolEvidence(
                file = selector.file,
                range = selector.range,
                name = selector.name,
                qualifiedIdentity = selector.qualifiedIdentity,
                kind = selector.kind,
                signature = selector.signature,
                compilerIdentity = selector.compilerIdentity,
            )

        /**
         * Proof transition: `(SymbolDiscoveryFileIdentity, Int, Int, String, String?, CompilerSymbolKind,
         * CanonicalCompilerSignature) -> Refinement< CompilerGroundedSymbolEvidence,
         * CompilerGroundedSymbolEvidenceFailure>`.
         *
         * Establishes a detached exact file, non-empty range, bounded name, explicit qualified identity state, closed
         * compiler kind, structured compiler signature, and its derived compiler identity.
         * [CompilerGroundedSymbolEvidenceFailure] is the closed expected failure. Raw PSI and compiler values may be
         * extracted only at the request-local native compiler boundary.
         */
        fun fromBoundary(
            file: SymbolDiscoveryFileIdentity,
            rawStartInclusive: Int,
            rawEndExclusive: Int,
            rawName: String,
            rawQualifiedIdentity: String?,
            kind: CompilerSymbolKind,
            signature: CanonicalCompilerSignature,
        ): Refinement<CompilerGroundedSymbolEvidence, CompilerGroundedSymbolEvidenceFailure> {
            val range =
                when (
                    val parsed =
                        ExactDeclarationTextRange.parse(
                            rawStartInclusive,
                            rawEndExclusive,
                        )
                ) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.INVALID_RANGE)
                }
            val name =
                when (val parsed = SymbolDiscoveryCandidateName.parse(rawName)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.INVALID_NAME)
                }
            val qualifiedIdentity =
                when (val parsed = ExactDeclarationQualifiedIdentity.fromBoundary(rawQualifiedIdentity)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.INVALID_QUALIFIED_IDENTITY)
                }
            if (!signature.supports(kind)) {
                return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.SIGNATURE_KIND_MISMATCH)
            }
            when (val admitted = signature.admitDeclarationAddress(file, range, qualifiedIdentity)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return admitted
            }
            return Refinement.Refined(
                CompilerGroundedSymbolEvidence(
                    file = file,
                    range = range,
                    name = name,
                    qualifiedIdentity = qualifiedIdentity,
                    kind = kind,
                    signature = signature,
                    compilerIdentity = CompilerSymbolIdentity.fromCanonicalSignature(signature),
                )
            )
        }

        /**
         * Restores persisted compiler evidence only when the stored identity is the exact projection of the retained
         * canonical signature.
         */
        fun restoreBoundary(
            file: SymbolDiscoveryFileIdentity,
            rawStartInclusive: Int,
            rawEndExclusive: Int,
            rawName: String,
            rawQualifiedIdentity: String?,
            kind: CompilerSymbolKind,
            signature: CanonicalCompilerSignature,
            compilerIdentity: CompilerSymbolIdentity,
        ): Refinement<CompilerGroundedSymbolEvidence, CompilerGroundedSymbolEvidenceFailure> =
            when (
                val evidence =
                    fromBoundary(
                        file = file,
                        rawStartInclusive = rawStartInclusive,
                        rawEndExclusive = rawEndExclusive,
                        rawName = rawName,
                        rawQualifiedIdentity = rawQualifiedIdentity,
                        kind = kind,
                        signature = signature,
                    )
            ) {
                is Refinement.Rejected -> evidence
                is Refinement.Refined ->
                    if (evidence.value.compilerIdentity == compilerIdentity) {
                        evidence
                    } else {
                        Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.COMPILER_IDENTITY_MISMATCH)
                    }
            }
    }
}

enum class SymbolSelectorFingerprintFailure {
    INVALID_FORMAT
}

@JvmInline
value class SymbolSelectorFingerprint private constructor(val value: String) {
    companion object {
        /**
         * Proof transition: `String -> Refinement<SymbolSelectorFingerprint, SymbolSelectorFingerprintFailure>`.
         *
         * Establishes the canonical lowercase SHA-256 fingerprint form. The closed expected failure is
         * [SymbolSelectorFingerprintFailure]. Raw text may enter only at compiler issue or protocol-token restoration
         * boundaries.
         */
        fun parse(raw: String): Refinement<SymbolSelectorFingerprint, SymbolSelectorFingerprintFailure> =
            if (
                raw.length == SYMBOL_SELECTOR_FINGERPRINT_HEX_LENGTH &&
                    raw.all { character -> character in '0'..'9' || character in 'a'..'f' }
            ) {
                Refinement.Refined(SymbolSelectorFingerprint(raw))
            } else {
                Refinement.Rejected(SymbolSelectorFingerprintFailure.INVALID_FORMAT)
            }
    }
}

enum class SymbolSelectorIssueFailure {
    FILE_MISMATCH,
    NAME_MISMATCH,
    START_OFFSET_MISMATCH,
    DECLARATION_KIND_MISMATCH,
    FINGERPRINT_MISMATCH,
}

/** Compiler-grounded exact symbol authority bound to one root, generation, scope, and declaration. */
class SymbolSelector
private constructor(
    val lease: SemanticReadAuthority,
    val scope: SymbolSearchScope,
    val constraints: SymbolDiscoveryConstraints,
    val file: SymbolDiscoveryFileIdentity,
    val range: ExactDeclarationTextRange,
    val name: SymbolDiscoveryCandidateName,
    val qualifiedIdentity: ExactDeclarationQualifiedIdentity,
    val kind: CompilerSymbolKind,
    val signature: CanonicalCompilerSignature,
    val compilerIdentity: CompilerSymbolIdentity,
    val fingerprint: SymbolSelectorFingerprint,
) {
    companion object {
        /**
         * Proof transition: `(SymbolDiscoverySelection, CompilerGroundedSymbolEvidence) -> Refinement<SymbolSelector,
         * SymbolSelectorIssueFailure>`.
         *
         * Establishes that compiler evidence resolves the selected file, name, and exact source offset, then seals
         * root, generation, complete scope, declaration location, and compiler identity under one opaque fingerprint.
         * [SymbolSelectorIssueFailure] is the closed expected failure. Compiler evidence may enter only from the
         * request-local native selector adapter.
         */
        fun issue(
            selection: SymbolDiscoverySelection,
            evidence: CompilerGroundedSymbolEvidence,
        ): Refinement<SymbolSelector, SymbolSelectorIssueFailure> {
            if (evidence.file != selection.candidate.location.file) {
                return Refinement.Rejected(SymbolSelectorIssueFailure.FILE_MISMATCH)
            }
            if (evidence.name != selection.candidate.name) {
                return Refinement.Rejected(SymbolSelectorIssueFailure.NAME_MISMATCH)
            }
            val location = selection.candidate.location as SymbolDiscoveryCandidateLocation.Declaration
            if (evidence.range.startInclusive != location.offset.value) {
                return Refinement.Rejected(SymbolSelectorIssueFailure.START_OFFSET_MISMATCH)
            }
            val kinds = selection.constraints.declarationKinds
            if (kinds != null && evidence.kind !in kinds.values) {
                return Refinement.Rejected(SymbolSelectorIssueFailure.DECLARATION_KIND_MISMATCH)
            }
            return Refinement.Refined(issue(selection.lease, selection.scope, evidence, selection.constraints))
        }

        /**
         * Proof transition: `(SemanticReadAuthority, SymbolSearchScope, CompilerGroundedSymbolEvidence) ->
         * SymbolSelector`.
         *
         * Issues exact selector authority from already compiler-grounded relation evidence. Raw compiler values cannot
         * enter this transition.
         */
        fun issue(
            lease: SemanticReadAuthority,
            scope: SymbolSearchScope,
            evidence: CompilerGroundedSymbolEvidence,
            constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
        ): SymbolSelector =
            SymbolSelector(
                lease = lease,
                scope = scope,
                constraints = constraints,
                file = evidence.file,
                range = evidence.range,
                name = evidence.name,
                qualifiedIdentity = evidence.qualifiedIdentity,
                kind = evidence.kind,
                signature = evidence.signature,
                compilerIdentity = evidence.compilerIdentity,
                fingerprint =
                    symbolSelectorFingerprint(
                        identity = lease.identity,
                        scope = scope,
                        evidence = evidence,
                        constraints = constraints,
                    ),
            )

        /**
         * Proof transition: `(SemanticReadAuthority, SymbolSearchScope, CompilerGroundedSymbolEvidence,
         * SymbolSelectorFingerprint) -> Refinement<SymbolSelector, SymbolSelectorIssueFailure>`.
         *
         * Restores exact selector authority only when every decoded fact reproduces the encoded fingerprint.
         * [SymbolSelectorIssueFailure] closes tampering and stale reconstruction.
         */
        fun restore(
            lease: SemanticReadAuthority,
            scope: SymbolSearchScope,
            evidence: CompilerGroundedSymbolEvidence,
            fingerprint: SymbolSelectorFingerprint,
            constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
        ): Refinement<SymbolSelector, SymbolSelectorIssueFailure> =
            if (
                symbolSelectorFingerprint(
                    identity = lease.identity,
                    scope = scope,
                    evidence = evidence,
                    constraints = constraints,
                ) == fingerprint
            ) {
                Refinement.Refined(issue(lease, scope, evidence, constraints))
            } else {
                Refinement.Rejected(SymbolSelectorIssueFailure.FINGERPRINT_MISMATCH)
            }
    }
}

enum class SymbolSelectorRevalidationFailure {
    DECLARATION_MOVED_OR_CHANGED
}

/** Proof that current compiler evidence is identical to one issued exact selector. */
class RevalidatedSymbolSelector private constructor(val selector: SymbolSelector) {
    companion object {
        /**
         * Proof transition: `(SymbolSelector, CompilerGroundedSymbolEvidence) -> Refinement< RevalidatedSymbolSelector,
         * SymbolSelectorRevalidationFailure>`.
         *
         * Establishes exact fingerprint identity under the selector's original root, generation, scope, location, and
         * compiler identity. [SymbolSelectorRevalidationFailure] is the closed expected failure. Compiler evidence may
         * enter only from the request-local native selector adapter.
         */
        fun validate(
            selector: SymbolSelector,
            evidence: CompilerGroundedSymbolEvidence,
        ): Refinement<RevalidatedSymbolSelector, SymbolSelectorRevalidationFailure> =
            if (
                symbolSelectorFingerprint(
                    identity = selector.lease.identity,
                    scope = selector.scope,
                    evidence = evidence,
                    constraints = selector.constraints,
                ) == selector.fingerprint
            ) {
                Refinement.Refined(RevalidatedSymbolSelector(selector))
            } else {
                Refinement.Rejected(SymbolSelectorRevalidationFailure.DECLARATION_MOVED_OR_CHANGED)
            }
    }
}

/** Detached public description projected from one exact selector. */
@ConsistentCopyVisibility
data class SymbolDescription
private constructor(
    val selector: SymbolSelector,
    val file: SymbolDiscoveryFileIdentity,
    val range: ExactDeclarationTextRange,
    /** UTF-16 offset of the source identifier, independent of the declaration start and selector identity. */
    val nameOffset: SymbolDiscoverySourceOffset?,
    val name: SymbolDiscoveryCandidateName,
    val qualifiedIdentity: ExactDeclarationQualifiedIdentity,
    val kind: CompilerSymbolKind,
    val signature: CanonicalCompilerSignature,
    val compilerIdentity: CompilerSymbolIdentity,
) {
    init {
        require(nameOffset == null || nameOffset.value in range.startInclusive until range.endExclusive)
    }

    companion object {
        /**
         * Proof transition: `SymbolSelector -> SymbolDescription`.
         *
         * Preserves the selector's root/generation authority and projects only detached compiler evidence. No PSI, VFS,
         * search scope, or compiler object crosses this contract boundary.
         */
        fun from(selector: SymbolSelector, nameOffset: SymbolDiscoverySourceOffset? = null): SymbolDescription =
            SymbolDescription(
                selector = selector,
                file = selector.file,
                range = selector.range,
                nameOffset = nameOffset,
                name = selector.name,
                qualifiedIdentity = selector.qualifiedIdentity,
                kind = selector.kind,
                signature = selector.signature,
                compilerIdentity = selector.compilerIdentity,
            )
    }
}

private fun CanonicalCompilerSignature.supports(kind: CompilerSymbolKind): Boolean =
    when (this) {
        is CanonicalCompilerSignature.Function ->
            kind == CompilerSymbolKind.FUNCTION || kind == CompilerSymbolKind.CONSTRUCTOR
        is CanonicalCompilerSignature.LocalFunction -> kind == address.kind.compilerKind()
        is CanonicalCompilerSignature.LocalProperty -> kind == CompilerSymbolKind.PROPERTY
        is CanonicalCompilerSignature.Property -> kind == CompilerSymbolKind.PROPERTY
        is CanonicalCompilerSignature.TypeAlias -> kind == CompilerSymbolKind.TYPE_ALIAS
        is CanonicalCompilerSignature.ClassLike -> kind == CompilerSymbolKind.CLASSLIKE
        is CanonicalCompilerSignature.EnumEntry -> kind == CompilerSymbolKind.ENUM_ENTRY
        is CanonicalCompilerSignature.AnonymousObject,
        is CanonicalCompilerSignature.LocalClass -> kind == CompilerSymbolKind.CLASSLIKE
    }

private fun CanonicalCompilerSignature.admitDeclarationAddress(
    file: SymbolDiscoveryFileIdentity,
    range: ExactDeclarationTextRange,
    qualifiedIdentity: ExactDeclarationQualifiedIdentity,
): Refinement<Unit, CompilerGroundedSymbolEvidenceFailure> {
    when (val address = declarationAddress) {
        is CompilerDeclarationAddress.Qualified ->
            if (
                qualifiedIdentity !is ExactDeclarationQualifiedIdentity.Available ||
                    qualifiedIdentity.value != address.identity.value
            )
                return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.QUALIFIED_IDENTITY_MISMATCH)
        is CompilerDeclarationAddress.Local -> {
            if (qualifiedIdentity != ExactDeclarationQualifiedIdentity.Unavailable)
                return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.QUALIFIED_IDENTITY_MISMATCH)
            if (address.address.file != file || address.address.range != range)
                return Refinement.Rejected(CompilerGroundedSymbolEvidenceFailure.LOCAL_ADDRESS_MISMATCH)
        }
    }
    return Refinement.Refined(Unit)
}
