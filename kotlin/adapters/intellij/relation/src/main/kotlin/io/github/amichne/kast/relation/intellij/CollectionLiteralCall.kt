@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.psi.KtImplementationDetail::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.ResolveResult
import com.intellij.psi.impl.source.resolve.ResolveCache
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.idea.references.AbstractKtReference
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/** The function that a collection literal calls on the companion of its expected type. */
internal const val COLLECTION_LITERAL_FUNCTION = "of"

/** `val bag: Bag = [1, 2]` calls `Bag.of(1, 2)`. The syntax has no word of its own, so each file with `[` is read. */
internal data object CollectionLiteral : ConventionSiteSyntax {
    override val spellings = listOf("[")

    override fun admits(element: PsiElement): Boolean =
        element is KtCollectionLiteralExpression && element.canCallFunction()
}

/** A literal in an annotation, or in the default value of an annotation parameter, is a constant array. */
private fun KtCollectionLiteralExpression.canCallFunction(): Boolean =
    getStrictParentOfType<KtAnnotationEntry>() == null &&
        generateSequence(getStrictParentOfType<KtParameter>()) { it.getStrictParentOfType() }
            .none { it.containingClass()?.isAnnotation() == true }

internal fun KtCollectionLiteralExpression.literalRoles(): List<ConventionCallRole> =
    if (canCallFunction()) listOf(ConventionCallRole.OPERATOR) else emptyList()

/** The Kotlin plugin has no reference for the call of a collection literal; [conventionSymbols] resolves it. */
internal class CollectionLiteralReference(literal: KtCollectionLiteralExpression) :
    AbstractKtReference<KtCollectionLiteralExpression>(literal) {
    override fun getRangeInElement(): TextRange = TextRange(0, element.textLength)

    override val resolvesByNames: Collection<Name>
        get() = listOf(Name.identifier(COLLECTION_LITERAL_FUNCTION))

    override val resolver: ResolveCache.PolyVariantResolver<KtReference>
        get() = ResolveCache.PolyVariantResolver { _, _ -> ResolveResult.EMPTY_ARRAY }
}

/** The function that K2 selects for a literal, or none when its expected type or an element has an error. */
internal fun KaSession.calledFunction(reference: CollectionLiteralReference): List<KaSymbol> =
    listOfNotNull(reference.expression.resolveSymbol())
