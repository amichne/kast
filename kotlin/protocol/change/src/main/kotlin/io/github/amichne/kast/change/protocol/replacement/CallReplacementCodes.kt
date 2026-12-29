package io.github.amichne.kast.change.protocol.replacement

import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipeProblem
import io.github.amichne.kast.change.contract.replacement.NameOnlyReference
import io.github.amichne.kast.change.contract.replacement.ResidueDetail
import io.github.amichne.kast.change.contract.replacement.ResidueReason
import io.github.amichne.kast.change.contract.replacement.UnsupportedDeclarationShape
import io.github.amichne.kast.protocol.contract.CallReplacementDetailDocument
import io.github.amichne.kast.protocol.contract.CallReplacementNameKindDocument
import io.github.amichne.kast.protocol.contract.CallReplacementReasonDocument
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeProblemDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.UnsupportedDeclarationShapeDocument
import io.github.amichne.kast.relation.contract.RelationLimitation

internal fun ResidueReason.document(): CallReplacementReasonDocument =
    when (this) {
        ResidueReason.PRECONDITION_FALSE -> CallReplacementReasonDocument.PRECONDITION_FALSE
        ResidueReason.PRECONDITION_UNKNOWN -> CallReplacementReasonDocument.PRECONDITION_UNKNOWN
        ResidueReason.CONFLICT -> CallReplacementReasonDocument.CONFLICT
        ResidueReason.GENERATED_SOURCE -> CallReplacementReasonDocument.GENERATED_SOURCE
        ResidueReason.POSTCONDITION_FAILED -> CallReplacementReasonDocument.POSTCONDITION_FAILED
        ResidueReason.WAIVED -> CallReplacementReasonDocument.WAIVED
    }

internal fun ResidueDetail.document(): CallReplacementDetailDocument =
    when (this) {
        ResidueDetail.CALLABLE_REFERENCE -> CallReplacementDetailDocument.CALLABLE_REFERENCE
        ResidueDetail.JAVA_SOURCE -> CallReplacementDetailDocument.JAVA_SOURCE
        ResidueDetail.ARGUMENT_NOT_NULL_LITERAL -> CallReplacementDetailDocument.ARGUMENT_NOT_NULL_LITERAL
        ResidueDetail.TYPE_ARGUMENTS -> CallReplacementDetailDocument.TYPE_ARGUMENTS
        ResidueDetail.EVALUATION_ORDER -> CallReplacementDetailDocument.EVALUATION_ORDER
        ResidueDetail.ARGUMENT_OMITTED -> CallReplacementDetailDocument.ARGUMENT_OMITTED
        ResidueDetail.CALL_UNRESOLVED -> CallReplacementDetailDocument.CALL_UNRESOLVED
        ResidueDetail.USE_NOT_RECOGNIZED -> CallReplacementDetailDocument.USE_NOT_RECOGNIZED
        ResidueDetail.SOURCE_ROOT_UNKNOWN -> CallReplacementDetailDocument.SOURCE_ROOT_UNKNOWN
        ResidueDetail.NAME_CAPTURED -> CallReplacementDetailDocument.NAME_CAPTURED
        ResidueDetail.COMMENT_LOST -> CallReplacementDetailDocument.COMMENT_LOST
        ResidueDetail.INSIDE_REPLACEMENT -> CallReplacementDetailDocument.INSIDE_REPLACEMENT
        ResidueDetail.GENERATED_SOURCE_ROOT -> CallReplacementDetailDocument.GENERATED_SOURCE_ROOT
        ResidueDetail.REPLACEMENT_UNRESOLVED -> CallReplacementDetailDocument.REPLACEMENT_UNRESOLVED
        ResidueDetail.RESULT_TYPE_DIFFERS -> CallReplacementDetailDocument.RESULT_TYPE_DIFFERS
        ResidueDetail.ARGUMENT_TYPE_DIFFERS -> CallReplacementDetailDocument.ARGUMENT_TYPE_DIFFERS
        ResidueDetail.COMPILER_ERROR -> CallReplacementDetailDocument.COMPILER_ERROR
        ResidueDetail.BINDING_MOVED -> CallReplacementDetailDocument.BINDING_MOVED
        ResidueDetail.NEARBY_TYPE_DIFFERS -> CallReplacementDetailDocument.NEARBY_TYPE_DIFFERS
        ResidueDetail.NOT_SETTLED -> CallReplacementDetailDocument.NOT_SETTLED
        ResidueDetail.RULE_WAIVER -> CallReplacementDetailDocument.RULE_WAIVER
    }

internal fun NameOnlyReference.document(): CallReplacementNameKindDocument =
    when (this) {
        NameOnlyReference.IMPORT -> CallReplacementNameKindDocument.IMPORT
        NameOnlyReference.DOCUMENTATION -> CallReplacementNameKindDocument.DOCUMENTATION
        NameOnlyReference.LABEL -> CallReplacementNameKindDocument.LABEL
    }

internal fun CallReplacementRecipeProblem.document(): CallReplacementRecipeProblemDocument =
    when (this) {
        CallReplacementRecipeProblem.NOT_IN_SOURCE -> CallReplacementRecipeProblemDocument.NOT_IN_SOURCE
        CallReplacementRecipeProblem.NOT_A_FUNCTION -> CallReplacementRecipeProblemDocument.NOT_A_FUNCTION
        CallReplacementRecipeProblem.NOT_A_CONSTRUCTOR -> CallReplacementRecipeProblemDocument.NOT_A_CONSTRUCTOR
        CallReplacementRecipeProblem.SAME_FUNCTION -> CallReplacementRecipeProblemDocument.SAME_FUNCTION
        CallReplacementRecipeProblem.UNKNOWN_PARAMETER -> CallReplacementRecipeProblemDocument.UNKNOWN_PARAMETER
        CallReplacementRecipeProblem.PARAMETER_REPEATED -> CallReplacementRecipeProblemDocument.PARAMETER_REPEATED
        CallReplacementRecipeProblem.ARGUMENT_USED_TWICE -> CallReplacementRecipeProblemDocument.ARGUMENT_USED_TWICE
        CallReplacementRecipeProblem.ARGUMENT_DROPPED -> CallReplacementRecipeProblemDocument.ARGUMENT_DROPPED
        CallReplacementRecipeProblem.PARAMETER_MISSING -> CallReplacementRecipeProblemDocument.PARAMETER_MISSING
    }

internal fun UnsupportedDeclarationShape.document(): UnsupportedDeclarationShapeDocument =
    when (this) {
        UnsupportedDeclarationShape.NOT_KOTLIN_SOURCE -> UnsupportedDeclarationShapeDocument.NOT_KOTLIN_SOURCE
        UnsupportedDeclarationShape.NOT_TOP_LEVEL -> UnsupportedDeclarationShapeDocument.NOT_TOP_LEVEL
        UnsupportedDeclarationShape.EXTENSION -> UnsupportedDeclarationShapeDocument.EXTENSION
        UnsupportedDeclarationShape.CONTEXT_PARAMETERS -> UnsupportedDeclarationShapeDocument.CONTEXT_PARAMETERS
        UnsupportedDeclarationShape.VARIABLE_ARGUMENTS -> UnsupportedDeclarationShapeDocument.VARIABLE_ARGUMENTS
        UnsupportedDeclarationShape.INNER_CLASS -> UnsupportedDeclarationShapeDocument.INNER_CLASS
    }

internal fun RelationLimitation.document(): RelationLimitationDocument =
    when (this) {
        RelationLimitation.RESULT_LIMIT_REACHED -> RelationLimitationDocument.RESULT_LIMIT_REACHED
        RelationLimitation.BYTE_LIMIT_REACHED -> RelationLimitationDocument.BYTE_LIMIT_REACHED
        RelationLimitation.WORK_LIMIT_REACHED -> RelationLimitationDocument.WORK_LIMIT_REACHED
        RelationLimitation.TIME_LIMIT_REACHED -> RelationLimitationDocument.TIME_LIMIT_REACHED
        RelationLimitation.DUMB_MODE_TRANSITION -> RelationLimitationDocument.DUMB_MODE_TRANSITION
        RelationLimitation.UNRESOLVED_TARGET -> RelationLimitationDocument.UNRESOLVED_TARGET
        RelationLimitation.UNSUPPORTED_ITEM -> RelationLimitationDocument.UNSUPPORTED_ITEM
        RelationLimitation.PROVIDER_FAILURE -> RelationLimitationDocument.PROVIDER_FAILURE
        RelationLimitation.PROVIDER_INCOMPLETE -> RelationLimitationDocument.PROVIDER_INCOMPLETE
        RelationLimitation.PROVIDER_STALLED -> RelationLimitationDocument.PROVIDER_STALLED
        RelationLimitation.CANDIDATE_LIMIT_REACHED -> RelationLimitationDocument.CANDIDATE_LIMIT_REACHED
        RelationLimitation.RETENTION_LIMIT_REACHED -> RelationLimitationDocument.RETENTION_LIMIT_REACHED
        RelationLimitation.PARTITION_INVENTORY_UNAVAILABLE -> RelationLimitationDocument.PARTITION_INVENTORY_UNAVAILABLE
        RelationLimitation.SOURCE_NOT_IMPORTED -> RelationLimitationDocument.SOURCE_NOT_IMPORTED
    }
