@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.change.intellij.replacement

import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportList
import org.jetbrains.kotlin.psi.KtLabelReferenceExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtTypeReference

/** One element of a text. No two elements of one [syntax] have the same place. */
internal data class ElementPlace(val syntax: Class<out KtElement>, val start: Int, val end: Int)

/** What the compiler says about each element of one text. The package and import lines have no facts. */
internal data class FileFacts(
    /** The type of each declaration that other files can read, when the source does not write it. */
    val signatures: Map<ElementPlace, List<TypeFact>>,
    /** The declarations that an element selects, also when it writes no name, as `for` and `by` do. */
    val selections: Map<ElementPlace, Set<BindingTarget>>,
    /** The type of each expression and local declaration, with the types that a smart cast adds. */
    val types: Map<ElementPlace, List<TypeFact>>,
)

internal fun KaSession.fileFacts(text: BindingText): FileFacts {
    val elements = PsiTreeUtil.collectElementsOfType(text.file, KtElement::class.java).filter { it.hasMeaning() }
    val untyped = elements.filterIsInstance<KtCallableDeclaration>().filter { it.typeReference == null }
    val (local, outer) = untyped.partition { KtPsiUtil.isLocal(it) }
    val values = elements.filterIsInstance<KtExpression>().filter { it.isValue() }
    return FileFacts(
        signatures = outer.associate { it.place() to declaredType(it, text) },
        selections = elements.associate { it.place() to selections(it, text) }.filterValues { it.isNotEmpty() },
        types =
            local.associate { it.place() to declaredType(it, text) } +
                values.associate { it.place() to valueTypes(it, text) },
    )
}

private fun KtElement.hasMeaning(): Boolean =
    PsiTreeUtil.getParentOfType(
        this,
        false,
        KtImportList::class.java,
        KtPackageDirective::class.java,
        KDoc::class.java,
    ) == null

/** An operator, a label and a name in a type select a declaration, but they have no value. */
private fun KtExpression.isValue(): Boolean =
    this !is KtDeclaration &&
        this !is KtOperationReferenceExpression &&
        this !is KtLabelReferenceExpression &&
        PsiTreeUtil.getParentOfType(this, KtTypeReference::class.java) == null

/**
 * The new text can qualify a changed call, and then a call of its result, as in `old()()`, starts at another place.
 * Therefore the arguments give the place of a call.
 */
private fun KtElement.place(): ElementPlace {
    val first = if (this is KtCallExpression) valueArgumentList ?: lambdaArguments.firstOrNull() ?: this else this
    return ElementPlace(javaClass, first.textRange.startOffset, textRange.endOffset)
}

private fun KaSession.selections(element: KtElement, text: BindingText): Set<BindingTarget> =
    element.references
        .filterIsInstance<KtReference>()
        .flatMap { it.resolveToSymbols() }
        .plus(receivers(element).flatMap { implicitReceiver(it) })
        .map { bindingTarget(it, text) }
        .toSet()

/** The receivers and context arguments of the call or the property read that [element] is. */
private fun KaSession.receivers(element: KtElement): List<KaReceiverValue> =
    if (element is KtCallExpression || element is KtNameReferenceExpression)
        element
            .resolveToCall()
            ?.successfulCallOrNull<KaCallableMemberCall<*, *>>()
            ?.partiallyAppliedSymbol
            ?.let { listOfNotNull(it.dispatchReceiver, it.extensionReceiver) + it.contextArguments }
            .orEmpty()
    else emptyList()

/** The declaration behind a receiver that the source does not write. Two of them can offer one member. */
private tailrec fun implicitReceiver(receiver: KaReceiverValue): List<KaSymbol> =
    when (receiver) {
        is KaImplicitReceiverValue -> listOf(receiver.symbol)
        is KaSmartCastedReceiverValue -> implicitReceiver(receiver.original)
        is KaExplicitReceiverValue -> emptyList()
    }

private fun KaSession.declaredType(declaration: KtCallableDeclaration, text: BindingText): List<TypeFact> =
    listOfNotNull((declaration.symbol as? KaCallableSymbol)?.returnType).map { typeFact(it, text) }

private fun KaSession.valueTypes(expression: KtExpression, text: BindingText): List<TypeFact> =
    (listOfNotNull(expression.expressionType, expression.smartCastInfo?.smartCastType) +
            receivers(expression).map { it.type })
        .map { typeFact(it, text) }
