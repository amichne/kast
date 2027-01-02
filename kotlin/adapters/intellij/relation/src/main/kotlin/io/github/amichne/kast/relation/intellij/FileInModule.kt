@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaImplementationDetail::class,
    org.jetbrains.kotlin.analysis.api.KaPlatformInterface::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.projectStructure.KaDanglingFileResolutionMode
import org.jetbrains.kotlin.analysis.api.projectStructure.contextModule
import org.jetbrains.kotlin.analysis.api.session.analyzeCopy
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleWithElementSourceModuleKindOrProduction
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory

/**
 * One Kotlin [file] as the compiler reads it in [module]. IntelliJ reads a file for one module only, so a copy of the
 * file stands for it in each other one.
 */
internal class FileInModule(private val file: KtFile, module: Module) {
    private val copy: KtFile =
        KtPsiFactory(file.project, false).createFile(file.name, file.text).also { copy ->
            copy.originalFile = file
            copy.contextModule = module.toKaSourceModuleWithElementSourceModuleKindOrProduction(file)
        }

    /** The declarations that [reference], which is in [file], names in the module. */
    fun targets(reference: PsiReference): TargetsInModule =
        when (val same = reference.inCopy()) {
            null -> TargetsInModule.Unread
            else ->
                analyzeCopy(copy, KaDanglingFileResolutionMode.PREFER_SELF) {
                    same
                        .targets()
                        .map { if (it.containingFile == copy) it.at(file) else it }
                        .let { all -> all.filterNotNull().takeIf { it.size == all.size } }
                        .let { if (it == null) TargetsInModule.Unread else TargetsInModule.Read(it.toSet()) }
                }
        }

    private fun PsiReference.inCopy(): PsiReference? =
        element.at(copy)?.references?.singleOrNull {
            it.javaClass == javaClass && it.rangeInElement == rangeInElement
        }

    private fun PsiElement.at(other: KtFile): PsiElement? =
        PsiTreeUtil.findElementOfClassAtRange(other, textRange.startOffset, textRange.endOffset, javaClass)
}

internal sealed interface TargetsInModule {
    /** No [targets] means that the name has no declaration in the module. */
    data class Read(val targets: Set<PsiElement>) : TargetsInModule

    /** The copy does not show the same place, so the targets can be any declaration. */
    data object Unread : TargetsInModule
}

/** The declarations that this reference names where it is. A view of Kotlin for Java stands for its declaration. */
internal fun PsiReference.targets(): List<PsiElement> =
    when (this) {
        is PsiPolyVariantReference -> multiResolve(false).mapNotNull { it.element }
        else -> listOfNotNull(resolve())
    }.map { (it as? KtLightElement<*, *>)?.kotlinOrigin ?: it }
