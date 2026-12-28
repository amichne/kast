@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationNullability
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypeArgument
import io.github.amichne.kast.symbol.contract.DeclarationVariance
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaDynamicType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.types.Variance

private const val MAX_TYPE_DEPTH = 32

/** Detaches one compiler type. A type below [MAX_TYPE_DEPTH] stays unresolved, so it proves no match. */
internal fun KaSession.declarationType(type: KaType, depth: Int = 0): DeclarationType {
    if (depth > MAX_TYPE_DEPTH) return DeclarationType.Unresolved
    return when (val expanded = type.fullyExpandedType) {
        is KaErrorType -> DeclarationType.Unresolved
        is KaFlexibleType ->
            range(declarationType(expanded.lowerBound, depth + 1), declarationType(expanded.upperBound, depth + 1))
        is KaDefinitelyNotNullType ->
            when (val original = declarationType(expanded.original, depth + 1)) {
                is DeclarationType.OfTypeParameter ->
                    original.copy(nullability = DeclarationNullability.DEFINITELY_NOT_NULL)
                is DeclarationType.OfClass,
                is DeclarationType.Between,
                DeclarationType.Dynamic,
                DeclarationType.Unnamed,
                DeclarationType.Unresolved -> original
            }
        is KaTypeParameterType -> DeclarationType.OfTypeParameter(expanded.name.asString(), nullability(expanded))
        is KaClassType -> classType(expanded, depth)
        is KaDynamicType -> DeclarationType.Dynamic
        // Source cannot write an intersection or a captured type; only inference makes them.
        is KaIntersectionType,
        is KaCapturedType -> DeclarationType.Unnamed
        else -> DeclarationType.Unresolved
    }
}

private fun KaSession.classType(type: KaClassType, depth: Int): DeclarationType {
    val classId = type.symbol.classId ?: return DeclarationType.Unnamed
    val name = classId.declarationClassName() ?: return DeclarationType.Unresolved
    val arguments = type.qualifiers.flatMap { it.typeArguments }.map { argument(it, depth) }
    return DeclarationType.OfClass(name, arguments, nullability(type))
}

private fun KaSession.argument(projection: KaTypeProjection, depth: Int): DeclarationTypeArgument =
    when (projection) {
        is KaStarTypeProjection -> DeclarationTypeArgument.Star
        is KaTypeArgumentWithVariance ->
            DeclarationTypeArgument.Projected(
                when (projection.variance) {
                    Variance.INVARIANT -> DeclarationVariance.INVARIANT
                    Variance.IN_VARIANCE -> DeclarationVariance.IN
                    Variance.OUT_VARIANCE -> DeclarationVariance.OUT
                },
                declarationType(projection.type, depth + 1),
            )
    }

private fun KaSession.nullability(type: KaType): DeclarationNullability =
    if (type.isMarkedNullable) DeclarationNullability.NULLABLE else DeclarationNullability.NOT_NULL

/** Bounds that differ only by null are one Java type; other bounds, such as the two lists, stay a range. */
private fun range(lower: DeclarationType, upper: DeclarationType): DeclarationType =
    if (lower == upper) lower else platformType(lower, upper) ?: DeclarationType.Between(lower, upper)

private fun platformType(lower: DeclarationType, upper: DeclarationType): DeclarationType? =
    when (lower) {
        is DeclarationType.OfClass ->
            lower.copy(nullability = DeclarationNullability.PLATFORM).takeIf { platform ->
                upper is DeclarationType.OfClass &&
                    platform == upper.copy(nullability = DeclarationNullability.PLATFORM)
            }
        is DeclarationType.OfTypeParameter ->
            lower.copy(nullability = DeclarationNullability.PLATFORM).takeIf { platform ->
                upper is DeclarationType.OfTypeParameter &&
                    platform == upper.copy(nullability = DeclarationNullability.PLATFORM)
            }
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> null
    }

internal fun ClassId.declarationClassName(): DeclarationClassName? =
    when (val name = DeclarationClassName.parse(asFqNameString())) {
        is Refinement.Refined -> name.value
        is Refinement.Rejected -> null
    }
