package io.github.amichne.kast.change.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.AddDeclarationSourceText
import io.github.amichne.kast.change.contract.ExpectedAddDeclarationDelta
import io.github.amichne.kast.change.contract.InstalledAddDeclarationIntent
import io.github.amichne.kast.change.contract.InstalledAddDeclarationIntentCompilation
import io.github.amichne.kast.change.contract.InstalledAddDeclarationIntentFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSelector
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtTypeAlias

internal fun compileIntentRead(
    project: Project,
    selector: SymbolSelector,
    declaration: AddDeclarationSourceText,
): InstalledAddDeclarationIntentCompilation {
    val source =
        selector.file as? SymbolDiscoveryFileIdentity.Workspace
            ?: return rejected(InstalledAddDeclarationIntentFailure.TARGET_UNAVAILABLE)
    val file =
        LocalFileSystem.getInstance().findFileByNioFile(Path.of(source.path.value))
            ?: return rejected(InstalledAddDeclarationIntentFailure.TARGET_UNAVAILABLE)
    if (!file.isValid) return rejected(InstalledAddDeclarationIntentFailure.TARGET_UNAVAILABLE)
    val target =
        PsiManager.getInstance(project).findFile(file) as? KtFile
            ?: return rejected(InstalledAddDeclarationIntentFailure.TARGET_NOT_KOTLIN)
    val anchors =
        target.declarations.filter { candidate ->
            candidate.textRange.startOffset == selector.range.startInclusive &&
                candidate.textRange.endOffset == selector.range.endExclusive
        }
    if (anchors.isEmpty() && target.containsNestedDeclaration(selector))
        return rejected(InstalledAddDeclarationIntentFailure.TARGET_NOT_TOP_LEVEL)
    if (anchors.size != 1) return rejected(InstalledAddDeclarationIntentFailure.TARGET_MOVED)
    val bodyTarget = selector.kind == CompilerSymbolKind.CLASSLIKE || selector.kind == CompilerSymbolKind.ENUM_ENTRY
    if (bodyTarget && (anchors.single() as? KtClassOrObject)?.body?.rBrace == null) {
        return rejected(InstalledAddDeclarationIntentFailure.TARGET_WITHOUT_BODY)
    }
    return compileAddition(project, target, declaration)
}

private fun KtFile.containsNestedDeclaration(selector: SymbolSelector): Boolean =
    PsiTreeUtil.collectElementsOfType(this, KtDeclaration::class.java).any { nested ->
        nested.textRange.startOffset == selector.range.startInclusive &&
            nested.textRange.endOffset == selector.range.endExclusive
    }

private fun compileAddition(
    project: Project,
    target: KtFile,
    declaration: AddDeclarationSourceText,
): InstalledAddDeclarationIntentCompilation {
    val parsed =
        try {
            KtPsiFactory(project, false).createDeclaration<KtDeclaration>(declaration.value)
        } catch (_: Exception) {
            return rejected(InstalledAddDeclarationIntentFailure.DECLARATION_REJECTED)
        }
    if (PsiTreeUtil.hasErrorElements(parsed)) {
        return rejected(InstalledAddDeclarationIntentFailure.DECLARATION_REJECTED)
    }
    val name = parsed.name ?: return rejected(InstalledAddDeclarationIntentFailure.COMPILER_IDENTITY_UNAVAILABLE)
    val kind = parsed.addDeclarationKind() ?: return rejected(InstalledAddDeclarationIntentFailure.DECLARATION_REJECTED)
    val delta =
        when (
            val admitted =
                ExpectedAddDeclarationDelta.admit(
                    target.packageFqName.asString(),
                    name,
                    kind,
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected ->
                return rejected(InstalledAddDeclarationIntentFailure.COMPILER_IDENTITY_UNAVAILABLE)
        }
    return InstalledAddDeclarationIntentCompilation.Compiled(InstalledAddDeclarationIntent(declaration, delta))
}

private fun KtDeclaration.addDeclarationKind(): AddDeclarationKind? =
    when (this) {
        is KtClass ->
            when {
                isInterface() -> AddDeclarationKind.INTERFACE
                isEnum() -> AddDeclarationKind.ENUM_CLASS
                isAnnotation() -> AddDeclarationKind.ANNOTATION_CLASS
                else -> AddDeclarationKind.CLASS
            }
        is KtObjectDeclaration -> AddDeclarationKind.OBJECT
        is KtNamedFunction -> AddDeclarationKind.FUNCTION
        is KtProperty -> AddDeclarationKind.PROPERTY
        is KtTypeAlias -> AddDeclarationKind.TYPE_ALIAS
        else -> null
    }

private fun rejected(failure: InstalledAddDeclarationIntentFailure): InstalledAddDeclarationIntentCompilation =
    InstalledAddDeclarationIntentCompilation.Rejected(failure)
