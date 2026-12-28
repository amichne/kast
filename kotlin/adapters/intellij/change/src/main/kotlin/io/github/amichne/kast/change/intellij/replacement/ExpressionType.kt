package io.github.amichne.kast.change.intellij.replacement

import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypeArgument
import io.github.amichne.kast.workspace.intellij.read.declarationType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtExpression

/** What the compiler says about the type of an expression. */
internal sealed interface ExpressionType {
    /** [functions] keeps the receivers of function types, because `A.() -> B` and `(A) -> B` are one class. */
    data class Known(val type: DeclarationType, val functions: List<FunctionTypeForm>) : ExpressionType

    /** The compiler gives no type, or a type without a name. Two such types prove no equality. */
    data object Unknown : ExpressionType
}

internal data class FunctionTypeForm(val receiver: Boolean, val contexts: Int)

internal fun ExpressionType.isShownEqual(other: ExpressionType): Boolean = this is ExpressionType.Known && this == other

internal fun KaSession.typeOf(expression: KtExpression): ExpressionType {
    val type = expression.expressionType
    val detached = type?.let { declarationType(it) }
    return if (type == null || detached == null || !detached.isNamed()) ExpressionType.Unknown
    else ExpressionType.Known(detached, functionForms(type, 0))
}

/** [declarationType] resolves no type below this depth either. */
private const val MAX_TYPE_DEPTH = 32

private fun KaSession.functionForms(type: KaType, depth: Int): List<FunctionTypeForm> =
    when (val expanded = type.fullyExpandedType) {
        is KaClassType ->
            if (depth > MAX_TYPE_DEPTH) emptyList()
            else {
                val own =
                    if (expanded is KaFunctionType)
                        listOf(FunctionTypeForm(expanded.hasReceiver, expanded.contextParameterTypes.size))
                    else emptyList()
                own +
                    expanded.qualifiers
                        .flatMap { it.typeArguments }
                        .mapNotNull { it.type }
                        .flatMap {
                            functionForms(it, depth + 1)
                        }
            }
        else -> emptyList()
    }

private fun DeclarationType.isNamed(): Boolean =
    when (this) {
        is DeclarationType.OfClass ->
            arguments.all { argument ->
                when (argument) {
                    DeclarationTypeArgument.Star -> true
                    is DeclarationTypeArgument.Projected -> argument.type.isNamed()
                }
            }
        is DeclarationType.Between -> lower.isNamed() && upper.isNamed()
        is DeclarationType.OfTypeParameter,
        DeclarationType.Dynamic -> true
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> false
    }
