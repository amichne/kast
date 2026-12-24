package conventions.closedflow

import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

internal val SUPPRESSIONS = setOf("Suppress", "SuppressWarnings")

/**
 * Detekt's `ForbiddenSuppress` compares exact names. A group, a qualified name or a constant therefore turns a forbidden
 * rule off without a finding, and the compiler obeys `warnings` in the same way.
 */
internal fun KtAnnotationEntry.hidesRules(): Boolean =
    shortName?.asString() in SUPPRESSIONS &&
        (typeReference?.text != "Suppress" ||
            valueArguments.isEmpty() ||
            valueArguments.any { it.isNamed() || !it.getArgumentExpression().namesOneRule() })

private fun KtExpression?.namesOneRule(): Boolean {
    val literal = (this as? KtStringTemplateExpression)?.entries?.singleOrNull() as? KtLiteralStringTemplateEntry
    val name = literal?.text.orEmpty()
    return ONE_RULE.matches(name) && name.lowercase() !in RULE_GROUPS
}

private val ONE_RULE = Regex("\\w+")

/** The names that the compiler or Detekt reads as more than one rule. A name with `-`, `:` or `.` is never one rule. */
private val RULE_GROUPS =
    setOf(
        "all",
        "comments",
        "complexity",
        "coroutines",
        "detekt",
        "exceptions",
        "formatting",
        "ktlint",
        "libraries",
        "naming",
        "performance",
        "ruleauthors",
        "style",
        "warnings",
    )
