package io.github.amichne.kast.change.intellij.replacement

import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiImportStatementBase
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.change.contract.replacement.ArgumentForm
import io.github.amichne.kast.change.contract.replacement.NameOnlyReference
import io.github.amichne.kast.change.contract.replacement.NameSpelling
import io.github.amichne.kast.change.contract.replacement.ObservedArgument
import io.github.amichne.kast.change.contract.replacement.ObservedCall
import io.github.amichne.kast.change.contract.replacement.ObservedTypeArguments
import io.github.amichne.kast.change.contract.replacement.ParameterName
import io.github.amichne.kast.change.contract.replacement.ResidueDetail
import io.github.amichne.kast.change.contract.replacement.UseText
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLabelReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector

/** The syntax around one selected name. */
internal sealed interface UseSyntax {
    data class NameOnly(val kind: NameOnlyReference) : UseSyntax

    /** [expression] is the text that shows the use. */
    data class Other(val expression: PsiElement, val detail: ResidueDetail) : UseSyntax

    /** [expression] is [call] with its package qualifier. */
    data class Call(val call: KtCallExpression, val expression: KtExpression) : UseSyntax
}

/** The file has no name at the place of a selected use, so it changed after the selection. */
internal data object NameAbsent

internal fun PsiFile.useSyntax(range: ExactDeclarationTextRange): Refinement<UseSyntax, NameAbsent> {
    val leaf = findElementAt(range.startInclusive)
    val name =
        generateSequence(leaf) { it.parent }
            .takeWhile { it !is PsiFile && it.textRange.startOffset == range.startInclusive }
            .firstOrNull { it.textRange.endOffset == range.endExclusive } ?: return Refinement.Rejected(NameAbsent)
    return Refinement.Refined(name.referenceSyntax())
}

private fun PsiElement.referenceSyntax(): UseSyntax =
    when {
        PsiTreeUtil.getParentOfType(
            this,
            false,
            KtImportDirective::class.java,
            PsiImportStatementBase::class.java,
        ) != null -> UseSyntax.NameOnly(NameOnlyReference.IMPORT)
        PsiTreeUtil.getParentOfType(this, KDocName::class.java, false) != null ->
            UseSyntax.NameOnly(NameOnlyReference.DOCUMENTATION)
        PsiTreeUtil.getParentOfType(this, KtLabelReferenceExpression::class.java, false) != null ->
            UseSyntax.NameOnly(NameOnlyReference.LABEL)
        else -> expressionSyntax()
    }

private fun PsiElement.expressionSyntax(): UseSyntax {
    val name = PsiTreeUtil.getParentOfType(this, KtSimpleNameExpression::class.java, false)
    val parent = name?.parent
    return when {
        name == null ->
            UseSyntax.Other(
                PsiTreeUtil.getParentOfType(this, PsiMethodCallExpression::class.java) ?: this,
                ResidueDetail.JAVA_SOURCE,
            )
        parent is KtCallableReferenceExpression && parent.callableReference === name ->
            UseSyntax.Other(parent, ResidueDetail.CALLABLE_REFERENCE)
        parent is KtCallExpression && parent.calleeExpression === name -> {
            val qualified = parent.getQualifiedExpressionForSelector()
            UseSyntax.Call(parent, qualified ?: parent)
        }
        else -> UseSyntax.Other(name, ResidueDetail.USE_NOT_RECOGNIZED)
    }
}

internal fun PsiElement.useText(): UseText {
    val start = textRange.startOffset
    return UseText(exactRange(), StringUtil.offsetToLineNumber(containingFile.text, start) + 1, text)
}

/** Each element that this package reads has text. */
internal fun PsiElement.exactRange(): ExactDeclarationTextRange =
    when (val range = ExactDeclarationTextRange.parse(textRange.startOffset, textRange.endOffset)) {
        is Refinement.Refined -> range.value
        is Refinement.Rejected -> error("A source element with text has an exact range")
    }

/** A resolved call, with the type of the call and of each argument by its place. */
internal data class ResolvedUse(val call: ObservedCall, val types: Map<ExactDeclarationTextRange, ExpressionType>)

/** The facts of a call of [old], or `null` when the compiler does not resolve it to [old] with each argument. */
internal fun KaSession.observe(use: UseSyntax.Call, old: PsiElement): ResolvedUse? {
    val resolved = use.call.resolveToCall()?.successfulFunctionCallOrNull()?.takeIf { it.symbol.psi == old }
    val expressions = use.call.valueArguments.mapNotNull { it.getArgumentExpression() }
    val arguments = expressions.mapNotNull { resolved?.argument(it) }
    return if (resolved == null || arguments.size != use.call.valueArguments.size) null
    else
        ResolvedUse(
            ObservedCall(
                expression = use.expression.exactRange(),
                spelling =
                    if (use.expression is KtDotQualifiedExpression) NameSpelling.QUALIFIED else NameSpelling.SHORT,
                typeArguments =
                    if (use.call.typeArgumentList == null) ObservedTypeArguments.ABSENT
                    else ObservedTypeArguments.WRITTEN,
                arguments = arguments,
                comments =
                    PsiTreeUtil.collectElementsOfType(use.expression, PsiComment::class.java).map { it.exactRange() },
            ),
            (expressions + use.expression).associate { it.exactRange() to typeOf(it) },
        )
}

private fun KaFunctionCall<*>.argument(expression: KtExpression): ObservedArgument? =
    valueArgumentMapping.entries
        .singleOrNull { PsiTreeUtil.isAncestor(expression, it.key, false) }
        ?.let { parameterName(it.value.symbol.name.asString()) }
        ?.let { ObservedArgument(it, expression.exactRange(), expression.form()) }

internal fun parameterName(raw: String): ParameterName? =
    when (val name = ParameterName.parse(raw)) {
        is Refinement.Refined -> name.value
        is Refinement.Rejected -> null
    }

private fun KtExpression.form(): ArgumentForm {
    val inner = generateSequence(this) { (it as? KtParenthesizedExpression)?.expression }.last()
    return if (inner is KtConstantExpression && inner.text == "null") ArgumentForm.NULL_LITERAL else ArgumentForm.OTHER
}
