package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAnnotationResolutionDocument
import io.github.amichne.kast.protocol.contract.QueryAnnotationsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationTypesDocument
import io.github.amichne.kast.protocol.contract.QueryFactsFailureDocument
import io.github.amichne.kast.protocol.contract.QueryModalityFactDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.query.contract.QueryFactGap
import io.github.amichne.kast.query.contract.QueryFactsFailure
import io.github.amichne.kast.query.contract.QuerySymbolFacts
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypes
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import io.github.amichne.kast.symbol.contract.render

internal fun QuerySymbolFacts.project(output: QueryOutputDocument.Symbols): FactsProjection {
    if (QuerySymbolFieldDocument.FACTS !in output.fields.values) return FactsProjection.NotSelected
    return when (this) {
        is QuerySymbolFacts.Returned -> value.project()
        is QuerySymbolFacts.Rejected -> FactsProjection.Unavailable
        QuerySymbolFacts.Pending -> FactsProjection.Rejected(FactsProjectionFailure.NOT_READ)
    }
}

private fun DeclarationFacts.project(): FactsProjection {
    val names = annotations.names.mapNotNull { ProtocolText.parse(it.value).refinedForQueryOrNull() }
    if (names.size != annotations.names.size) return FactsProjection.Rejected(FactsProjectionFailure.ANNOTATIONS)
    val annotationNames =
        BoundedProtocolList.create(names).refinedForQueryOrNull()
            ?: return FactsProjection.Rejected(FactsProjectionFailure.ANNOTATIONS)
    val written = modifiers.map { it.document() }.sortedBy { it.ordinal }
    val modifierNames =
        BoundedProtocolList.create(written).refinedForQueryOrNull()
            ?: return FactsProjection.Rejected(FactsProjectionFailure.MODIFIERS)
    val declaredTypes =
        when (val projected = types.project()) {
            TypesProjection.NotCallable -> null
            is TypesProjection.Projected -> projected.document
            is TypesProjection.Rejected -> return FactsProjection.Rejected(projected.failure)
        }
    return FactsProjection.Projected(
        QueryDeclarationFactsDocument(
            annotations = QueryAnnotationsDocument(annotations.resolution.document(), annotationNames),
            modifiers = modifierNames,
            modality = modality.document(),
            types = declaredTypes,
        )
    )
}

private sealed interface TypesProjection {
    data object NotCallable : TypesProjection

    data class Projected(val document: QueryDeclarationTypesDocument) : TypesProjection

    data class Rejected(val failure: FactsProjectionFailure) : TypesProjection
}

private fun DeclarationTypes.project(): TypesProjection =
    when (this) {
        DeclarationTypes.NotCallable -> TypesProjection.NotCallable
        is DeclarationTypes.Variable -> {
            val result = ProtocolText.parse(type.render()).refinedForQueryOrNull()
            if (result == null) TypesProjection.Rejected(FactsProjectionFailure.RESULT_TYPE)
            else QueryDeclarationTypesDocument(result = result).with(context, receiver)
        }
        is DeclarationTypes.Function -> {
            val list = ProtocolText.parse(renderParameters()).refinedForQueryOrNull()
            val returned = ProtocolText.parse(result.render()).refinedForQueryOrNull()
            when {
                list == null -> TypesProjection.Rejected(FactsProjectionFailure.PARAMETERS)
                returned == null -> TypesProjection.Rejected(FactsProjectionFailure.RESULT_TYPE)
                else -> QueryDeclarationTypesDocument(parameters = list, result = returned).with(context, receiver)
            }
        }
    }

private fun QueryDeclarationTypesDocument.with(
    parameters: List<DeclarationType>,
    declared: DeclarationReceiver,
): TypesProjection {
    val scoped =
        if (parameters.isEmpty()) this
        else
            when (val text = ProtocolText.parse(parameters.joinToString(", ", "(", ")") { it.render() })) {
                is Refinement.Refined -> copy(context = text.value)
                is Refinement.Rejected -> return TypesProjection.Rejected(FactsProjectionFailure.CONTEXT_PARAMETERS)
            }
    return when (declared) {
        DeclarationReceiver.Absent -> TypesProjection.Projected(scoped)
        is DeclarationReceiver.Present ->
            when (val text = ProtocolText.parse(declared.type.render())) {
                is Refinement.Refined -> TypesProjection.Projected(scoped.copy(receiver = text.value))
                is Refinement.Rejected -> TypesProjection.Rejected(FactsProjectionFailure.RECEIVER_TYPE)
            }
    }
}

private fun DeclarationAnnotationResolution.document(): QueryAnnotationResolutionDocument =
    when (this) {
        DeclarationAnnotationResolution.COMPLETE -> QueryAnnotationResolutionDocument.COMPLETE
        DeclarationAnnotationResolution.INCOMPLETE -> QueryAnnotationResolutionDocument.INCOMPLETE
    }

private fun DeclarationModalityFact.document(): QueryModalityFactDocument =
    when (this) {
        is DeclarationModalityFact.Effective -> modality.document()
        DeclarationModalityFact.PluginNotApplied -> QueryModalityFactDocument.PLUGIN_NOT_APPLIED
    }

private fun DeclarationModality.document(): QueryModalityFactDocument =
    when (this) {
        DeclarationModality.ABSTRACT -> QueryModalityFactDocument.ABSTRACT
        DeclarationModality.FINAL -> QueryModalityFactDocument.FINAL
        DeclarationModality.OPEN -> QueryModalityFactDocument.OPEN
        DeclarationModality.SEALED -> QueryModalityFactDocument.SEALED
    }

private fun DeclarationModifier.document(): QueryModifierDocument =
    when (this) {
        DeclarationModifier.ABSTRACT -> QueryModifierDocument.ABSTRACT
        DeclarationModifier.ACTUAL -> QueryModifierDocument.ACTUAL
        DeclarationModifier.CONST -> QueryModifierDocument.CONST
        DeclarationModifier.DATA -> QueryModifierDocument.DATA
        DeclarationModifier.EXPECT -> QueryModifierDocument.EXPECT
        DeclarationModifier.EXTERNAL -> QueryModifierDocument.EXTERNAL
        DeclarationModifier.INFIX -> QueryModifierDocument.INFIX
        DeclarationModifier.INLINE -> QueryModifierDocument.INLINE
        DeclarationModifier.OPEN -> QueryModifierDocument.OPEN
        DeclarationModifier.OPERATOR -> QueryModifierDocument.OPERATOR
        DeclarationModifier.OVERRIDE -> QueryModifierDocument.OVERRIDE
        DeclarationModifier.SEALED -> QueryModifierDocument.SEALED
        DeclarationModifier.SUSPEND -> QueryModifierDocument.SUSPEND
        DeclarationModifier.VALUE -> QueryModifierDocument.VALUE
    }

/** Names every failure, so a new one cannot reach the protocol without a document value. */
internal fun QueryFactsFailure.document(): QueryFactsFailureDocument =
    when (this) {
        is QueryFactsFailure.Unproven -> gap.document()
        is QueryFactsFailure.Rejected -> reason.document()
    }

private fun QueryFactGap.document(): QueryFactsFailureDocument =
    when (this) {
        QueryFactGap.ANNOTATION_UNRESOLVED -> QueryFactsFailureDocument.ANNOTATION_UNRESOLVED
        QueryFactGap.TYPE_UNRESOLVED -> QueryFactsFailureDocument.TYPE_UNRESOLVED
        QueryFactGap.TYPE_PARAMETERS_UNDECIDED -> QueryFactsFailureDocument.TYPE_PARAMETERS_UNDECIDED
        QueryFactGap.MODALITY_PLUGIN_NOT_APPLIED -> QueryFactsFailureDocument.MODALITY_PLUGIN_NOT_APPLIED
    }

private fun SymbolExactRejection.document(): QueryFactsFailureDocument =
    when (this) {
        SymbolExactRejection.WORKSPACE_NOT_READY -> QueryFactsFailureDocument.WORKSPACE_NOT_READY
        SymbolExactRejection.WORKSPACE_ROOT_MISMATCH -> QueryFactsFailureDocument.WORKSPACE_ROOT_MISMATCH
        SymbolExactRejection.STALE_GENERATION -> QueryFactsFailureDocument.STALE_GENERATION
        SymbolExactRejection.SCOPE_REJECTED -> QueryFactsFailureDocument.SCOPE_REJECTED
        SymbolExactRejection.WORKSPACE_INDEX_UNAVAILABLE -> QueryFactsFailureDocument.WORKSPACE_INDEX_UNAVAILABLE
        SymbolExactRejection.NATIVE_FAILURE -> QueryFactsFailureDocument.NATIVE_FAILURE
        SymbolExactRejection.STALE_LOCATION -> QueryFactsFailureDocument.STALE_LOCATION
        SymbolExactRejection.OUTSIDE_SCOPE -> QueryFactsFailureDocument.OUTSIDE_SCOPE
        SymbolExactRejection.AMBIGUOUS_DECLARATION -> QueryFactsFailureDocument.AMBIGUOUS_DECLARATION
        SymbolExactRejection.UNSUPPORTED_DECLARATION -> QueryFactsFailureDocument.UNSUPPORTED_DECLARATION
        SymbolExactRejection.COMPILER_IDENTITY_UNAVAILABLE -> QueryFactsFailureDocument.COMPILER_IDENTITY_UNAVAILABLE
        SymbolExactRejection.DECLARATION_MOVED_OR_CHANGED -> QueryFactsFailureDocument.DECLARATION_MOVED_OR_CHANGED
        SymbolExactRejection.COMPILER_CONTRACT_VIOLATION -> QueryFactsFailureDocument.COMPILER_CONTRACT_VIOLATION
    }
