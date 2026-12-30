package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceSite
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * The names that a declaration in a shared folder uses, and that another module of the folder can bind to another
 * declaration. IntelliJ resolves them for one module, so a read that starts at the declaration can miss a row there.
 */
internal object SharedDeclarationNames {
    /** The names in the whole text of [subject], which hold each of its calls. */
    fun inBody(subject: PsiNamedElement): List<UnreadSourceSite> = differing(listOf(subject))

    /** The names of each supertype of the class of [subject], and of each class above it. */
    fun inSupertypes(subject: PsiNamedElement): List<UnreadSourceSite> = differing(subject.supertypeLists())

    /** The first such name of each file. */
    private fun differing(parts: List<PsiElement>): List<UnreadSourceSite> =
        parts
            .groupBy { it.containingFile?.virtualFile }
            .mapNotNull { (file, inFile) ->
                if (file == null || !file.isInLocalFileSystem) null
                else {
                    val readings = SourceReadings(inFile.first().project, file)
                    if (readings.others.isEmpty()) null
                    else
                        inFile
                            .firstNotNullOfOrNull { it.firstDiffering(readings) }
                            ?.let { site ->
                                UnreadSourceSite(file.toNioPath(), site.textRange.startOffset, site.textRange.endOffset)
                            }
                }
            }

    private fun PsiElement.firstDiffering(readings: SourceReadings): PsiElement? =
        PsiTreeUtil.collectElements(this) { true }
            .firstOrNull { element -> element.references.any { it.canDiffer(readings) } }

    /** A local declaration or a parameter hides each other one of its name, in each module. */
    private fun PsiReference.canDiffer(readings: SourceReadings): Boolean {
        val names = names()
        val target = if (names.isEmpty()) null else resolve()
        return !target.isLocal() && names.any { readings.canDiffer(it, target) }
    }

    private fun PsiReference.names(): Collection<String> =
        when (this) {
            is KtReference -> resolvesByNames.map { it.asString() }
            is PsiJavaCodeReferenceElement -> listOfNotNull(referenceName)
            else -> emptyList()
        }

    private fun PsiElement?.isLocal(): Boolean =
        when (this) {
            is KtParameter -> !hasValOrVar()
            is KtDeclaration -> KtPsiUtil.isLocal(this)
            else -> false
        }

    private fun PsiNamedElement.supertypeLists(): List<PsiElement> {
        val start =
            PsiTreeUtil.getNonStrictParentOfType(this, KtClassOrObject::class.java)?.toLightClass()
                ?: PsiTreeUtil.getNonStrictParentOfType(this, PsiClass::class.java)
        val classes = if (start == null) emptyList() else listOf(start) + InheritanceUtil.getSuperClasses(start)
        return classes.flatMap { declared ->
            when (declared) {
                is KtLightClass -> listOfNotNull(declared.kotlinOrigin?.getSuperTypeList())
                else -> listOfNotNull(declared.extendsList, declared.implementsList)
            }
        }
    }
}
