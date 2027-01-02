package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationMeaning
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtObjectDeclaration

/**
 * Native reference search lists an import alias of a class and each place where the alias names the class. It leaves
 * out a place where the alias stands for the class's companion, as in `Alias.member()` or in the link `[Alias.member]`.
 * An alias holds within its file, so each aliasing import that the search reports selects one file to read. There, a
 * name spelled as the alias enters the inventory when K2 resolves it to a companion or cannot resolve it; confirmation
 * then proves its exact target. A name that K2 resolves to any other declaration is one the native search lists itself.
 */
internal class AliasedCompanionUses(
    private val projection: IntellijK2RelationProjection,
    meaning: RelationMeaning,
    subject: PsiNamedElement,
) {
    private val applies = meaning == RelationMeaning.References && subject is KtClassOrObject
    private val imports = linkedSetOf<KtImportDirective>()

    fun observe(reference: PsiReference) {
        if (!applies) return
        val directive = PsiTreeUtil.getParentOfType(reference.element, KtImportDirective::class.java, false) ?: return
        if (directive.aliasName != null) imports += directive
    }

    fun sites(): List<PsiReference> = imports.flatMap { directive ->
        val alias = directive.aliasName
        val file = directive.containingFile as? KtFile
        if (alias == null || file == null) emptyList()
        else
            PsiTreeUtil.collectElementsOfType(file, KtNameReferenceExpression::class.java)
                .filter { it.getReferencedName() == alias && standsForCompanion(it) }
                .map { it.mainReference } +
                PsiTreeUtil.collectElementsOfType(file, KDocName::class.java)
                    .filter { it.getNameText() == alias }
                    .map { it.mainReference }
                    .filter(projection::linksCompanion)
    }

    private fun standsForCompanion(site: KtNameReferenceExpression): Boolean =
        when (val resolved = projection.resolve(site.mainReference)) {
            is IntellijK2ResolvedDeclaration.Found ->
                (resolved.declaration as? KtObjectDeclaration)?.isCompanion() == true
            is IntellijK2ResolvedDeclaration.Unsupported,
            IntellijK2ResolvedDeclaration.Unresolved -> true
            IntellijK2ResolvedDeclaration.InvokeReceiver,
            is IntellijK2ResolvedDeclaration.FunctionInvocation,
            is IntellijK2ResolvedDeclaration.ParameterInvocation,
            is IntellijK2ResolvedDeclaration.SourceLess -> false
        }
}
