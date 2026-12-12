package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.ReferenceAuthorityMismatch

enum class CanonicalSelectorEncodingFailure {
    UNSUPPORTED_SCOPE,
    TOKEN_REJECTED,
}

sealed interface CanonicalSelectorEncoding {
    data class Encoded(val token: ProtocolText) : CanonicalSelectorEncoding

    data class Rejected(val failure: CanonicalSelectorEncodingFailure) : CanonicalSelectorEncoding
}

enum class CanonicalSelectorDecodingFailure {
    REVALIDATION_WRONG_KIND,
    REVALIDATION_UNRETAINED,
    REVALIDATION_EXPIRED,
    REVALIDATION_CAPACITY,
    REVALIDATION_WORK_LIMIT_REACHED,
    REVALIDATION_TIME_LIMIT_REACHED,
    REVALIDATION_RETIRED,
    REVALIDATION_CAPTURE_UNAVAILABLE,
    REVALIDATION_WORKSPACE_MISMATCH,
    REVALIDATION_OWNER_MISMATCH,
    REVALIDATION_WORKSPACE_NOT_READY,
    REVALIDATION_BASIS_MOVED,
    REVALIDATION_CONTENT_CHANGED,
    REVALIDATION_CONTENT_UNCOMMITTED,
    REVALIDATION_SCOPE_REJECTED,
    REVALIDATION_DECLARATION_MISSING,
    REVALIDATION_UNSUPPORTED_DECLARATION,
    REVALIDATION_AMBIGUOUS,
    REVALIDATION_COMPILER_IDENTITY_CHANGED,
    REVALIDATION_COMPILER_UNAVAILABLE,
    INVALID_TOKEN_STRUCTURE,
    INVALID_PAYLOAD_ENCODING,
    PAYLOAD_DIGEST_MISMATCH,
    MALFORMED_DOCUMENT,
    INVALID_DOCUMENT,
    INCOMPATIBLE_WORKSPACE,
    INCOMPATIBLE_AUTHORITY,
    STALE_AUTHORITY,
    UNAVAILABLE,
    UNSUPPORTED_REFERENCE_VERSION,
    LIVE_AUTHORITY_REQUIRED,
}

sealed interface CanonicalSelectorDecoding<out Value> {
    data class Decoded<Value>(val value: Value) : CanonicalSelectorDecoding<Value>

    data class Rejected
    private constructor(
        val failure: CanonicalSelectorDecodingFailure,
        val authorityMismatch: ReferenceAuthorityMismatch?,
    ) : CanonicalSelectorDecoding<Nothing> {
        constructor(failure: CanonicalSelectorDecodingFailure) : this(failure, null)

        companion object {
            fun staleAuthority(mismatch: ReferenceAuthorityMismatch): Rejected =
                Rejected(CanonicalSelectorDecodingFailure.STALE_AUTHORITY, mismatch)
        }
    }
}
