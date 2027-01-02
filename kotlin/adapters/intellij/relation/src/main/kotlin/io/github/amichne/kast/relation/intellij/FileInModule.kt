@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaImplementationDetail::class,
    org.jetbrains.kotlin.analysis.api.KaPlatformInterface::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import org.jetbrains.kotlin.analysis.api.analyze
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

    private fun PsiReference.inCopy(): PsiReference? {
        val own = element.uses()
        val same = element.at(copy)?.uses().orEmpty()
        // One place can have two equal references, such as the name in `count += 1`, which reads it and writes it.
        return same.getOrNull(own.indexOfFirst { it === this }).takeIf { own.size == same.size }
            ?: same.singleEqual(this)
    }

    /** IntelliJ has no reference for each call that Kotlin writes without a name, such as one of `equals` in `when`. */
    private fun PsiElement.uses(): List<PsiReference> = references.toList().ifEmpty { conventionReferences() }

    private fun List<PsiReference>.singleEqual(reference: PsiReference): PsiReference? = singleOrNull {
        it.javaClass == reference.javaClass && it.rangeInElement == reference.rangeInElement
    }

    /** The same element of [other], which has the same text. Its place is exact also for an element without text. */
    private fun PsiElement.at(other: KtFile): PsiElement? =
        generateSequence(this) { it.parent }
            .takeWhile { it !is PsiFile }
            .map { element -> generateSequence(element.prevSibling) { it.prevSibling }.count() }
            .toList()
            .foldRight<Int, PsiElement?>(other) { place, parent ->
                generateSequence(parent?.firstChild) { it.nextSibling }.elementAtOrNull(place)
            }
            ?.takeIf { it.javaClass == javaClass && it.textRange == textRange }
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
        is WhenEqualityReference,
        is CollectionLiteralReference -> analyze(element) { conventionSymbols(this@targets).mapNotNull { it.psi } }
        is PsiPolyVariantReference -> multiResolve(false).mapNotNull { it.element }
        else -> listOfNotNull(resolve())
    }.map { (it as? KtLightElement<*, *>)?.kotlinOrigin ?: it }
