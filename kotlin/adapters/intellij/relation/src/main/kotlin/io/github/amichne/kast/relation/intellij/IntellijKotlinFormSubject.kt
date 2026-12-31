package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiMethod
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.kotlinForm
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule

/**
 * Kotlin writes `table.keys` for `keySet()` and `text[0]` for `charAt(0)`. The searches read the Java name, so they
 * would miss such a use, and the compiler gives no symbol to compare an override with. The calls that the method itself
 * makes do not depend on its Kotlin form.
 */
internal fun IntellijK2RelationProjection.admitKotlinForm(
    subject: IntellijRelationSubjectLookup.Found,
    meaning: RelationMeaning,
): IntellijRelationSubjectLookup =
    when (meaning) {
        RelationMeaning.Callees -> subject
        RelationMeaning.References,
        RelationMeaning.Callers,
        RelationMeaning.TypeUses,
        RelationMeaning.Implementations,
        RelationMeaning.Inheritors,
        RelationMeaning.Overrides,
        RelationMeaning.Supers ->
            if (hasKotlinForm(subject))
                IntellijRelationSubjectLookup.Rejected(IntellijRelationSubjectFailure.UNSUPPORTED_SUBJECT)
            else subject
    }

private fun IntellijK2RelationProjection.hasKotlinForm(subject: IntellijRelationSubjectLookup.Found): Boolean {
    val method = subject.declaration
    return method is PsiMethod && observation.observedAnalyze(method.kaModule(null)) { kotlinForm(method) != null }
}
