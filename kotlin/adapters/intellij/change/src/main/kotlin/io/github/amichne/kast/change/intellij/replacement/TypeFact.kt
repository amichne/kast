package io.github.amichne.kast.change.intellij.replacement

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaDynamicType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.types.Variance

/**
 * A compiler type in a form that both texts of a file share. It also has a form for the types that source cannot write,
 * such as the type of an anonymous object, because those occur in unchanged code.
 */
internal sealed interface TypeFact {
    data class OfDeclaration(
        val declaration: BindingTarget,
        val nullable: Boolean,
        val arguments: List<TypeArgumentFact>,
        val functions: List<FunctionTypeForm>,
    ) : TypeFact

    data class Between(val lower: TypeFact, val upper: TypeFact) : TypeFact

    data class NotNull(val type: TypeFact) : TypeFact

    data class AllOf(val types: Set<TypeFact>) : TypeFact

    data class Captured(val projection: TypeArgumentFact) : TypeFact

    data object Dynamic : TypeFact

    /** The code has a compiler error here. The comparison of the errors decides about it. */
    data object Erroneous : TypeFact

    /** Kast cannot describe the type, so two of them prove nothing. */
    class Unidentified : TypeFact
}

internal sealed interface TypeArgumentFact {
    data object Star : TypeArgumentFact

    data class Projected(val variance: Variance, val type: TypeFact) : TypeArgumentFact
}

/** A recursive type has no end, so a type below this depth stays unidentified. */
private const val MAX_FACT_DEPTH = 32

internal fun KaSession.typeFact(type: KaType, text: BindingText, depth: Int = 0): TypeFact =
    if (depth > MAX_FACT_DEPTH) TypeFact.Unidentified()
    else
        when (val expanded = type.fullyExpandedType) {
            is KaClassType ->
                TypeFact.OfDeclaration(
                    declaration = bindingTarget(expanded.symbol, text),
                    nullable = expanded.isMarkedNullable,
                    arguments =
                        expanded.qualifiers.flatMap { it.typeArguments }.map { argumentFact(it, text, depth + 1) },
                    functions = functionForm(expanded),
                )
            is KaTypeParameterType ->
                TypeFact.OfDeclaration(
                    declaration = bindingTarget(expanded.symbol, text),
                    nullable = expanded.isMarkedNullable,
                    arguments = emptyList(),
                    functions = emptyList(),
                )
            is KaFlexibleType ->
                TypeFact.Between(
                    typeFact(expanded.lowerBound, text, depth + 1),
                    typeFact(expanded.upperBound, text, depth + 1),
                )
            is KaDefinitelyNotNullType -> TypeFact.NotNull(typeFact(expanded.original, text, depth + 1))
            is KaIntersectionType -> TypeFact.AllOf(expanded.conjuncts.map { typeFact(it, text, depth + 1) }.toSet())
            is KaCapturedType -> TypeFact.Captured(argumentFact(expanded.projection, text, depth + 1))
            is KaDynamicType -> TypeFact.Dynamic
            is KaErrorType -> TypeFact.Erroneous
            else -> TypeFact.Unidentified()
        }

private fun KaSession.argumentFact(argument: KaTypeProjection, text: BindingText, depth: Int): TypeArgumentFact =
    when (argument) {
        is KaStarTypeProjection -> TypeArgumentFact.Star
        is KaTypeArgumentWithVariance ->
            TypeArgumentFact.Projected(argument.variance, typeFact(argument.type, text, depth))
    }

internal fun functionForm(type: KaClassType): List<FunctionTypeForm> =
    if (type is KaFunctionType) listOf(FunctionTypeForm(type.hasReceiver, type.contextParameterTypes.size))
    else emptyList()
