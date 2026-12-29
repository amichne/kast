package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * A compiled Kotlin or Java declaration can be the subject of a source search. Its body was never source, so outgoing
 * calls are unread rather than absent. Convention coverage qualifies the uses that Kotlin property and operator syntax
 * can make without writing the subject's name.
 */
internal fun IntellijRelationSubjectLookup.Found.admitBinary(meaning: RelationMeaning): IntellijRelationSubjectLookup =
    when {
        evidence.file is SymbolDiscoveryFileIdentity.Workspace -> this
        declaration !is KtNamedDeclaration && declaration !is PsiMember ->
            IntellijRelationSubjectLookup.Rejected(IntellijRelationSubjectFailure.UNSUPPORTED_SUBJECT)
        else ->
            when (meaning) {
                RelationMeaning.Callees ->
                    IntellijRelationSubjectLookup.Rejected(IntellijRelationSubjectFailure.UNSUPPORTED_SUBJECT)
                RelationMeaning.References,
                RelationMeaning.Callers,
                RelationMeaning.TypeUses,
                RelationMeaning.Implementations,
                RelationMeaning.Inheritors,
                RelationMeaning.Overrides,
                RelationMeaning.Supers -> this
            }
    }

/**
 * Where source can name this declaration. The platform takes only the modules that read the library of a compiled one.
 * Another module can have the same dependency without a readable copy, and its calls then do not resolve.
 */
internal fun PsiNamedElement.namedScope(): SearchScope {
    val native = PsiSearchHelper.getInstance(project).getUseScope(this)
    return if (isBinaryDeclaration()) native.union(GlobalSearchScope.projectScope(project)) else native
}
