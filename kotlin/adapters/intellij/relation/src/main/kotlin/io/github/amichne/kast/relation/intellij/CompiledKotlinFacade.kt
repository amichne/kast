package io.github.amichne.kast.relation.intellij

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty

/*
 * With `@JvmMultifileClass`, several files make one facade, such as `CollectionsKt`. The facade inherits its methods
 * from its parts, such as `CollectionsKt__CollectionsKt`. Kotlin and the index name the declaration of the facade, and
 * Java resolves a call to the one of the part. A package of one library cannot declare one signature twice, so the
 * decompiled text pairs the two.
 */

internal fun KtCallableDeclaration.isInCompiledFacade(): Boolean = isBinaryDeclaration() && parent is KtFile

/** The declaration of the facade for a declaration of the facade or of one of its parts. */
internal fun KtCallableDeclaration.inFacade(): IntellijNamedTarget {
    val scope = GlobalSearchScope.allScope(project)
    val name = fqName?.asString().orEmpty()
    val named =
        when (this) {
            is KtNamedFunction -> KotlinTopLevelFunctionFqnNameIndex.get(name, project, scope)
            is KtProperty -> KotlinTopLevelPropertyFqnNameIndex.get(name, project, scope)
            else -> emptyList()
        }
    val directory = containingFile.virtualFile?.parent
    val declared = named.singleOrNull {
        it.isBinaryDeclaration() && it.containingFile.virtualFile?.parent == directory && it.text == text
    }
    return declared?.let(IntellijNamedTarget::Declared) ?: IntellijNamedTarget.Unknown
}

/** The methods of the parts that Java calls for this declaration of a facade. The platform gives it none. */
internal fun KtCallableDeclaration.partMethods(): List<PsiMethod> {
    val file = containingFile.virtualFile
    val facade =
        listOfNotNull((parent as? KtFile)?.packageFqName?.asString()?.ifEmpty { null }, file?.nameWithoutExtension)
            .joinToString(".")
    return JavaPsiFacade.getInstance(project)
        .findClasses(facade, GlobalSearchScope.allScope(project))
        .filter { it.containingFile?.virtualFile == file }
        .flatMap { it.allMethods.toList() }
        .filter { method ->
            val origin = (method as? KtLightMethod)?.kotlinOrigin as? KtCallableDeclaration
            origin?.name == name && origin?.text == text
        }
}
