@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
    org.jetbrains.kotlin.psi.KtImplementationDetail::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.ResolveResult
import com.intellij.psi.impl.source.resolve.ResolveCache
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.AbstractKtReference
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/** `when (value) { other -> … }` calls `equals`. */
internal data object WhenEquality : ConventionSiteSyntax {
    override val spellings = listOf("when")

    override fun admits(element: PsiElement): Boolean =
        element is KtWhenConditionWithExpression && element.comparedWhen() != null
}

/**
 * `when (value) { other -> … }` calls `value.equals(other)`. The Kotlin plugin has no reference for that call, so its
 * own resolution knows no target; [conventionSymbols] resolves it.
 */
internal class WhenEqualityReference(condition: KtWhenConditionWithExpression) :
    AbstractKtReference<KtWhenConditionWithExpression>(condition) {
    override fun getRangeInElement(): TextRange = TextRange(0, element.textLength)

    override val resolvesByNames: Collection<Name>
        get() = listOf(EQUALS)

    override val resolver: ResolveCache.PolyVariantResolver<KtReference>
        get() = ResolveCache.PolyVariantResolver { _, _ -> ResolveResult.EMPTY_ARRAY }
}

/** The functions that a convention site calls. */
internal fun KaSession.conventionSymbols(reference: KtReference): Collection<KaSymbol> =
    when (reference) {
        is WhenEqualityReference -> {
            val compared = reference.expression.comparedWhen()?.let { subjectType(it) }
            listOfNotNull(compared?.let { equality(it) } ?: equality(buildClassType(StandardClassIds.Any)))
        }
        is CollectionLiteralReference -> calledFunction(reference)
        else -> reference.resolveToSymbols()
    }

/** `when (val name = value)` compares the variable. Its declaration is an expression, but not one of that type. */
private fun KaSession.subjectType(compared: KtWhenExpression): KaType? =
    compared.subjectVariable?.symbol?.returnType ?: compared.subjectExpression?.expressionType

private val EQUALS = Name.identifier("equals")

private fun KaSession.equality(type: KaType): KaSymbol? =
    type
        .withNullability(isMarkedNullable = false)
        .scope
        ?.declarationScope
        ?.callables(EQUALS)
        ?.filterIsInstance<KaNamedFunctionSymbol>()
        ?.firstOrNull { it.isOperator && it.valueParameters.size == 1 }
        ?.fakeOverrideOriginal

/** The `when` whose subject this condition compares. A comparison with the literal `null` is an identity test. */
internal fun KtWhenConditionWithExpression.comparedWhen(): KtWhenExpression? =
    getStrictParentOfType<KtWhenExpression>()?.takeIf {
        it.subjectExpression != null && expression?.let(KtPsiUtil::isNullConstant) != true
    }
