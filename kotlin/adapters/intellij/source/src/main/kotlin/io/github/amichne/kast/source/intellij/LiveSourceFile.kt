package io.github.amichne.kast.source.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import io.github.amichne.kast.source.contract.RegionSelection
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import org.jetbrains.kotlin.psi.KtFile

/** A committed workspace source file in a language whose declarations source reads can address. */
internal sealed interface LiveSourceFile {
    val psi: PsiFile

    val packageName: String

    data class Kotlin(override val psi: KtFile) : LiveSourceFile {
        override val packageName: String
            get() = psi.packageFqName.asString()
    }

    /**
     * Java source reads text, declarations and anchors. Structural regions and entities walk Kotlin syntax, so a Java
     * file rejects them as unsupported instead of reporting them absent.
     */
    data class Java(override val psi: PsiJavaFile) : LiveSourceFile {
        override val packageName: String
            get() = psi.packageName
    }

    companion object {
        fun admit(psi: PsiFile?): LiveSourceFile? =
            when (psi) {
                is KtFile -> Kotlin(psi)
                is PsiJavaFile -> if (psi.virtualFile?.fileType == JavaFileType.INSTANCE) Java(psi) else null
                else -> null
            }
    }
}

internal fun LiveSourceFile.admits(region: RegionSelection): Boolean =
    when (this) {
        is LiveSourceFile.Kotlin -> true
        is LiveSourceFile.Java ->
            when (region) {
                RegionSelection.Anchor,
                RegionSelection.File -> true
                is RegionSelection.Body,
                is RegionSelection.Enclosing -> false
            }
    }

/** Java members that Kotlin reads as declarations, in the closed family discovery assigns them. */
internal fun PsiElement.javaDeclarationFamily(): CompilerSymbolKind? =
    when (this) {
        is PsiClass -> if (name != null) CompilerSymbolKind.CLASSLIKE else null
        is PsiMethod -> if (isConstructor) CompilerSymbolKind.CONSTRUCTOR else CompilerSymbolKind.FUNCTION
        is PsiEnumConstant -> CompilerSymbolKind.ENUM_ENTRY
        is PsiRecordComponent,
        is PsiField -> CompilerSymbolKind.PROPERTY
        else -> null
    }

internal fun PsiNamedElement.matchesJavaDiscoveryKind(kind: SymbolDiscoveryKind): Boolean =
    when (kind) {
        SymbolDiscoveryKind.CLASS -> this is PsiClass && name != null
        SymbolDiscoveryKind.SYMBOL -> javaDeclarationFamily() != null
        SymbolDiscoveryKind.FILE,
        SymbolDiscoveryKind.TEXT -> false
    }
