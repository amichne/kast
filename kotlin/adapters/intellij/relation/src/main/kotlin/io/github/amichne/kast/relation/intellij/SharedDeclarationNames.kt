package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceSite
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.lexer.KtTokens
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
    fun inBody(subject: PsiNamedElement): List<UnreadSourceSite> = differing(listOf(subject)) { false }

    /** The names of each supertype of the class of [subject], and of each class above it. */
    fun inSupertypes(subject: PsiNamedElement): List<UnreadSourceSite> =
        subject.accessorNames().let { members ->
            differing(subject.supertypeLists()) { target -> hierarchyCanDiffer(target, members) }
        }

    /** The first such name of each file. */
    private fun differing(
        parts: List<PsiElement>,
        targetCanDiffer: SourceReadings.(PsiElement?) -> Boolean,
    ): List<UnreadSourceSite> =
        parts
            .groupBy { it.containingFile?.virtualFile }
            .mapNotNull { (file, inFile) ->
                if (file == null || !file.isInLocalFileSystem) null
                else {
                    val readings = SourceReadings(inFile.first().project, file)
                    if (readings.others.isEmpty()) null
                    else
                        inFile
                            .firstNotNullOfOrNull { part ->
                                part.firstUse { readings.canDiffer(it) || readings.targetCanDiffer(it.target) }
                            }
                            ?.let { site ->
                                UnreadSourceSite(file.toNioPath(), site.textRange.startOffset, site.textRange.endOffset)
                            }
                }
            }

    private fun PsiElement.firstUse(matches: (UsedName) -> Boolean): PsiElement? {
        val file = NamedInFile.of(containingFile)
        return PsiTreeUtil.collectElements(this) { true }
            .firstOrNull { element -> element.references.any { use -> use.used(file).any(matches) } }
    }

    /**
     * What [this] names, for each of its targets. A local declaration or a parameter hides each other one of its name,
     * in each module, and a package is no use.
     */
    private fun PsiReference.used(file: NamedInFile): List<UsedName> {
        val written = writtenName()
        val targets = if (this is KtReference || this is PsiJavaCodeReferenceElement) targets() else emptyList()
        return when {
            targets.isNotEmpty() ->
                targets.filterNot { it.isLocal() || it is PsiPackage }.map { UsedName(written, it, file) }
            written != null -> listOf(UsedName(written, null, file))
            else -> emptyList()
        }
    }

    private fun PsiReference.targets(): List<PsiElement> =
        when (this) {
            is PsiPolyVariantReference -> multiResolve(false).mapNotNull { it.element }
            else -> listOfNotNull(resolve())
        }

    /**
     * The name in the text of the reference. An operator, a loop, an index and a call of a value have none, and the
     * compiler resolves each one in the module that it reads: without a target, it is built in or no such use.
     */
    private fun PsiReference.writtenName(): String? =
        when (this) {
            is KtSimpleNameReference ->
                expression.takeIf { it.getReferencedNameElementType() == KtTokens.IDENTIFIER }?.getReferencedName()
            is PsiJavaCodeReferenceElement -> referenceName
            else -> null
        }

    private fun PsiElement?.isLocal(): Boolean =
        when (this) {
            is KtParameter -> !hasValOrVar()
            is KtDeclaration -> KtPsiUtil.isLocal(this)
            else -> false
        }

    /** The names of [this] member for the JVM. A property has the names of its accessors, and a class has none. */
    private fun PsiNamedElement.accessorNames(): Set<String> =
        when (this) {
            is KtClassOrObject -> emptySet()
            is KtDeclaration -> toLightMethods().mapTo(hashSetOf()) { it.name }
            is PsiMethod -> setOf(name)
            else -> emptySet()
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
