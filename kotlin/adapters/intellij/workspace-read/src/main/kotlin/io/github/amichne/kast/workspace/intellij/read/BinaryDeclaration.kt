package io.github.amichne.kast.workspace.intellij.read

import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiNamedElement
import org.jetbrains.kotlin.psi.KtFile

/** Whether a class file declares this, and not the source of the workspace or the source that a library attaches. */
fun PsiNamedElement.isBinaryDeclaration(): Boolean =
    (containingFile as? KtFile)?.isCompiled == true || this is PsiCompiledElement
