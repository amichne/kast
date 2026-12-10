package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryRelationFailureDocument
import io.github.amichne.kast.relation.contract.RelationReadRejection

/** Names every relation rejection, so a new one cannot reach the protocol without a document value. */
internal fun RelationReadRejection.document(): QueryRelationFailureDocument =
    when (this) {
        RelationReadRejection.WORKSPACE_NOT_READY -> QueryRelationFailureDocument.WORKSPACE_NOT_READY
        RelationReadRejection.WORKSPACE_ROOT_MISMATCH -> QueryRelationFailureDocument.WORKSPACE_ROOT_MISMATCH
        RelationReadRejection.STALE_GENERATION -> QueryRelationFailureDocument.STALE_GENERATION
        RelationReadRejection.SCOPE_REJECTED -> QueryRelationFailureDocument.SCOPE_REJECTED
        RelationReadRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL ->
            QueryRelationFailureDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL
        RelationReadRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS ->
            QueryRelationFailureDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
        RelationReadRejection.SCOPE_DIRECTORY_ABSENT -> QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT
        RelationReadRejection.WORKSPACE_INDEX_UNAVAILABLE -> QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE
        RelationReadRejection.STALE_SELECTOR -> QueryRelationFailureDocument.STALE_SELECTOR
        RelationReadRejection.OUTSIDE_SCOPE -> QueryRelationFailureDocument.OUTSIDE_SCOPE
        RelationReadRejection.AMBIGUOUS_SUBJECT -> QueryRelationFailureDocument.AMBIGUOUS_SUBJECT
        RelationReadRejection.UNSUPPORTED_SUBJECT -> QueryRelationFailureDocument.UNSUPPORTED_SUBJECT
        RelationReadRejection.COMPILER_IDENTITY_UNAVAILABLE ->
            QueryRelationFailureDocument.COMPILER_IDENTITY_UNAVAILABLE
        RelationReadRejection.CONTINUATION_CURSOR_MOVED -> QueryRelationFailureDocument.CONTINUATION_CURSOR_MOVED
        RelationReadRejection.COMPILER_CONTRACT_VIOLATION -> QueryRelationFailureDocument.COMPILER_CONTRACT_VIOLATION
        RelationReadRejection.COMPILER_RUNTIME_FAILURE -> QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE
        RelationReadRejection.COMPILER_LINKAGE_FAILURE -> QueryRelationFailureDocument.COMPILER_LINKAGE_FAILURE
    }
