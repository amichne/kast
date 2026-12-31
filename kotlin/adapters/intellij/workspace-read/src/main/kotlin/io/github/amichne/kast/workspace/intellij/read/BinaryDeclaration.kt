package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtFile

/** Whether a class file declares this, and not the source of the workspace or the source that a library attaches. */
fun PsiElement.isBinaryDeclaration(): Boolean =
    (containingFile as? KtFile)?.isCompiled == true || this is PsiCompiledElement

/**
 * The module that compiles this. A declaration of a class file has none, also when the content of a module holds the
 * file: another module can read this file as a library, and nothing connects the two.
 */
fun PsiElement.compilingModule(): Module? =
    if (isBinaryDeclaration()) null else ModuleUtilCore.findModuleForPsiElement(this)

/** [compilingModule] and each other module that compiles the same source folder. */
fun PsiElement.compilingModules(): Set<Module> =
    when (val reader = compilingModule()) {
        null -> emptySet()
        else ->
            containingFile?.virtualFile?.let { IntellijProjectSourceMembership.owners(project, it) }.orEmpty() + reader
    }
