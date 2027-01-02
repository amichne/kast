@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.types.Variance

/** What tells one member from another with the same name. It holds no compiler type, so it outlives its session. */
internal sealed interface CallableShape {
    /** [bounds] holds the upper bounds of each type parameter of the function. */
    data class Function(
        val bounds: List<List<TypeShape>>,
        val context: List<TypeShape>,
        val receiver: List<TypeShape>,
        val parameters: List<TypeShape>,
    ) : CallableShape

    data class Variable(val context: List<TypeShape>, val receiver: List<TypeShape>) : CallableShape
}

internal sealed interface TypeShape {
    data class OfClass(val id: ClassId, val nullable: Boolean, val arguments: List<TypeShape>) : TypeShape

    /** An `expect` class and the class of its alias can give type parameters other names, but not another order. */
    data class OfTypeParameter(val scope: TypeParameterScope, val position: Int, val nullable: Boolean) : TypeShape

    /** A Java type, which is each type between its bounds. */
    data class Flexible(val lower: TypeShape, val upper: TypeShape) : TypeShape

    data object Star : TypeShape

    /** An argument with `in` or `out`. */
    data class Projected(val variance: Variance, val type: TypeShape) : TypeShape

    data class Other(val text: String) : TypeShape
}

internal enum class TypeParameterScope {
    CALLABLE,
    CLASS,
    OUTER,
}

internal fun KaSession.shape(callable: KaCallableSymbol): CallableShape {
    val parameters =
        mapOf(
            TypeParameterScope.CALLABLE to callable.typeParameters,
            TypeParameterScope.CLASS to (callable.containingDeclaration as? KaClassSymbol)?.typeParameters.orEmpty(),
        )
    val receiver = listOfNotNull(callable.receiverParameter).map { shape(it.returnType, parameters) }
    val context = callable.contextReceivers.map { shape(it.type, parameters) }
    return when (callable) {
        is KaFunctionSymbol ->
            CallableShape.Function(
                bounds = callable.typeParameters.map { bounds(it, parameters) },
                context = context,
                receiver = receiver,
                parameters = callable.valueParameters.map { shape(it.returnType, parameters) },
            )
        is KaVariableSymbol -> CallableShape.Variable(context, receiver)
    }
}

/** A type parameter without a bound has the bound `Any?`. */
private fun KaSession.bounds(
    parameter: KaTypeParameterSymbol,
    parameters: Map<TypeParameterScope, List<KaTypeParameterSymbol>>,
): List<TypeShape> = parameter.upperBounds.ifEmpty { listOf(builtinTypes.nullableAny) }.map { shape(it, parameters) }

private fun KaSession.shape(
    type: KaType,
    parameters: Map<TypeParameterScope, List<KaTypeParameterSymbol>>,
): TypeShape =
    when (val expanded = type.fullyExpandedType) {
        is KaFlexibleType ->
            TypeShape.Flexible(shape(expanded.lowerBound, parameters), shape(expanded.upperBound, parameters))
        is KaClassType ->
            TypeShape.OfClass(
                id = expanded.classId,
                nullable = expanded.isMarkedNullable,
                arguments =
                    expanded.typeArguments.map { argument ->
                        when (argument) {
                            is KaStarTypeProjection -> TypeShape.Star
                            is KaTypeArgumentWithVariance -> argument.shape(shape(argument.type, parameters))
                        }
                    },
            )
        is KaTypeParameterType -> {
            val scope = parameters.entries.firstOrNull { expanded.symbol in it.value }?.key ?: TypeParameterScope.OUTER
            val position = parameters[scope].orEmpty().indexOf(expanded.symbol)
            TypeShape.OfTypeParameter(scope = scope, position = position, nullable = expanded.isMarkedNullable)
        }
        else -> TypeShape.Other(expanded.toString())
    }

private fun KaTypeArgumentWithVariance.shape(type: TypeShape): TypeShape =
    when (val declared = variance) {
        Variance.INVARIANT -> type
        Variance.IN_VARIANCE,
        Variance.OUT_VARIANCE -> TypeShape.Projected(declared, type)
    }

/** The class that an `actual typealias` gives to an `expect` class on this platform, or [id] itself. */
internal fun KaSession.expandedClass(id: ClassId): ClassId =
    when (val alias = findClassLike(id)) {
        is KaTypeAliasSymbol -> alias.expandedType.expandedSymbol?.classId ?: id
        null,
        is KaAnonymousObjectSymbol,
        is KaNamedClassSymbol -> id
    }

/** Whether an `expect` member with this shape has [actual] as its member. [expand] names the class on that platform. */
internal fun CallableShape.matches(actual: CallableShape, expand: (ClassId) -> ClassId): Boolean =
    when (this) {
        is CallableShape.Function ->
            actual is CallableShape.Function &&
                bounds.size == actual.bounds.size &&
                bounds.zip(actual.bounds).all { (left, right) -> left.matchesInAnyOrder(right, expand) } &&
                context.matches(actual.context, expand) &&
                receiver.matches(actual.receiver, expand) &&
                parameters.matches(actual.parameters, expand)
        is CallableShape.Variable ->
            actual is CallableShape.Variable &&
                context.matches(actual.context, expand) &&
                receiver.matches(actual.receiver, expand)
    }

private fun List<TypeShape>.matches(actual: List<TypeShape>, expand: (ClassId) -> ClassId): Boolean =
    size == actual.size && zip(actual).all { (left, right) -> left.matches(right, expand) }

private fun List<TypeShape>.matchesInAnyOrder(actual: List<TypeShape>, expand: (ClassId) -> ClassId): Boolean =
    size == actual.size && all { left -> actual.any { left.matches(it, expand) } }

private fun TypeShape.matches(actual: TypeShape, expand: (ClassId) -> ClassId): Boolean =
    when {
        actual is TypeShape.Flexible -> matches(actual.lower, expand) || matches(actual.upper, expand)
        this is TypeShape.Flexible -> lower.matches(actual, expand) || upper.matches(actual, expand)
        this is TypeShape.OfClass && actual is TypeShape.OfClass ->
            expand(id) == expand(actual.id) &&
                nullable == actual.nullable &&
                arguments.matches(actual.arguments, expand)
        this is TypeShape.Projected && actual is TypeShape.Projected ->
            variance == actual.variance && type.matches(actual.type, expand)
        else -> this == actual
    }
