package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.QueryRelationFailureDocument
import kotlinx.serialization.Serializable

@Serializable
internal enum class QueryRelationFailureWireDocument {
    WORKSPACE_NOT_READY,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    SCOPE_REJECTED,
    SCOPE_SOURCE_SET_NOT_IN_MODEL,
    SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
    SCOPE_DIRECTORY_ABSENT,
    WORKSPACE_INDEX_UNAVAILABLE,
    STALE_SELECTOR,
    OUTSIDE_SCOPE,
    AMBIGUOUS_SUBJECT,
    UNSUPPORTED_SUBJECT,
    COMPILER_IDENTITY_UNAVAILABLE,
    CONTINUATION_CURSOR_MOVED,
    COMPILER_CONTRACT_VIOLATION,
    COMPILER_RUNTIME_FAILURE,
    COMPILER_LINKAGE_FAILURE,
}

/** Both directions name every value, so the contract and the wire cannot drift apart by one name. */
internal fun QueryRelationFailureDocument.toWireDocument(): QueryRelationFailureWireDocument =
    when (this) {
        QueryRelationFailureDocument.WORKSPACE_NOT_READY -> QueryRelationFailureWireDocument.WORKSPACE_NOT_READY
        QueryRelationFailureDocument.WORKSPACE_ROOT_MISMATCH -> QueryRelationFailureWireDocument.WORKSPACE_ROOT_MISMATCH
        QueryRelationFailureDocument.STALE_GENERATION -> QueryRelationFailureWireDocument.STALE_GENERATION
        QueryRelationFailureDocument.SCOPE_REJECTED -> QueryRelationFailureWireDocument.SCOPE_REJECTED
        QueryRelationFailureDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL ->
            QueryRelationFailureWireDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL
        QueryRelationFailureDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS ->
            QueryRelationFailureWireDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
        QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT -> QueryRelationFailureWireDocument.SCOPE_DIRECTORY_ABSENT
        QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE ->
            QueryRelationFailureWireDocument.WORKSPACE_INDEX_UNAVAILABLE
        QueryRelationFailureDocument.STALE_SELECTOR -> QueryRelationFailureWireDocument.STALE_SELECTOR
        QueryRelationFailureDocument.OUTSIDE_SCOPE -> QueryRelationFailureWireDocument.OUTSIDE_SCOPE
        QueryRelationFailureDocument.AMBIGUOUS_SUBJECT -> QueryRelationFailureWireDocument.AMBIGUOUS_SUBJECT
        QueryRelationFailureDocument.UNSUPPORTED_SUBJECT -> QueryRelationFailureWireDocument.UNSUPPORTED_SUBJECT
        QueryRelationFailureDocument.COMPILER_IDENTITY_UNAVAILABLE ->
            QueryRelationFailureWireDocument.COMPILER_IDENTITY_UNAVAILABLE
        QueryRelationFailureDocument.CONTINUATION_CURSOR_MOVED ->
            QueryRelationFailureWireDocument.CONTINUATION_CURSOR_MOVED
        QueryRelationFailureDocument.COMPILER_CONTRACT_VIOLATION ->
            QueryRelationFailureWireDocument.COMPILER_CONTRACT_VIOLATION
        QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE ->
            QueryRelationFailureWireDocument.COMPILER_RUNTIME_FAILURE
        QueryRelationFailureDocument.COMPILER_LINKAGE_FAILURE ->
            QueryRelationFailureWireDocument.COMPILER_LINKAGE_FAILURE
    }

internal fun QueryRelationFailureWireDocument.toContract(): QueryRelationFailureDocument =
    when (this) {
        QueryRelationFailureWireDocument.WORKSPACE_NOT_READY -> QueryRelationFailureDocument.WORKSPACE_NOT_READY
        QueryRelationFailureWireDocument.WORKSPACE_ROOT_MISMATCH -> QueryRelationFailureDocument.WORKSPACE_ROOT_MISMATCH
        QueryRelationFailureWireDocument.STALE_GENERATION -> QueryRelationFailureDocument.STALE_GENERATION
        QueryRelationFailureWireDocument.SCOPE_REJECTED -> QueryRelationFailureDocument.SCOPE_REJECTED
        QueryRelationFailureWireDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL ->
            QueryRelationFailureDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL
        QueryRelationFailureWireDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS ->
            QueryRelationFailureDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
        QueryRelationFailureWireDocument.SCOPE_DIRECTORY_ABSENT -> QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT
        QueryRelationFailureWireDocument.WORKSPACE_INDEX_UNAVAILABLE ->
            QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE
        QueryRelationFailureWireDocument.STALE_SELECTOR -> QueryRelationFailureDocument.STALE_SELECTOR
        QueryRelationFailureWireDocument.OUTSIDE_SCOPE -> QueryRelationFailureDocument.OUTSIDE_SCOPE
        QueryRelationFailureWireDocument.AMBIGUOUS_SUBJECT -> QueryRelationFailureDocument.AMBIGUOUS_SUBJECT
        QueryRelationFailureWireDocument.UNSUPPORTED_SUBJECT -> QueryRelationFailureDocument.UNSUPPORTED_SUBJECT
        QueryRelationFailureWireDocument.COMPILER_IDENTITY_UNAVAILABLE ->
            QueryRelationFailureDocument.COMPILER_IDENTITY_UNAVAILABLE
        QueryRelationFailureWireDocument.CONTINUATION_CURSOR_MOVED ->
            QueryRelationFailureDocument.CONTINUATION_CURSOR_MOVED
        QueryRelationFailureWireDocument.COMPILER_CONTRACT_VIOLATION ->
            QueryRelationFailureDocument.COMPILER_CONTRACT_VIOLATION
        QueryRelationFailureWireDocument.COMPILER_RUNTIME_FAILURE ->
            QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE
        QueryRelationFailureWireDocument.COMPILER_LINKAGE_FAILURE ->
            QueryRelationFailureDocument.COMPILER_LINKAGE_FAILURE
    }
