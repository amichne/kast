package io.github.amichne.kast.cli

import io.github.amichne.kast.protocol.contract.CanonicalOperation

/** Finite hosted operations whose process schemas retain live authority or pre-admission failures. */
internal fun CanonicalOperation.supportsLiveEvidence(): Boolean =
    when (this) {
        CanonicalOperation.QUERY_RUN,
        CanonicalOperation.SOURCE_READ,
        CanonicalOperation.DIAGNOSTIC_CHECK,
        CanonicalOperation.DECLARED_EFFECTS_CHECK,
        CanonicalOperation.CALL_REPLACEMENT_PLAN,
        CanonicalOperation.INSPECTION_RUN,
        CanonicalOperation.CHANGE_PLAN,
        CanonicalOperation.CHANGE_APPLY,
        CanonicalOperation.CHANGE_RECOVER,
        CanonicalOperation.CHANGE_RESTORE,
        CanonicalOperation.CHANGE_CLEANUP -> true
        CanonicalOperation.WORKSPACE_LIFECYCLE,
        CanonicalOperation.CHANGE -> false
    }
