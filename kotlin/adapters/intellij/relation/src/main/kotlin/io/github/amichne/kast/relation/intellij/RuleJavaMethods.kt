@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.javaInterop.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.name.Name

/**
 * The classes named [owner] that Java resolution finds. A Kotlin class that Java resolution reads as a light class
 * binds through the Kotlin index alone, so it never spends the candidate limit twice.
 */
internal fun javaClasses(project: Project, owner: String, scope: GlobalSearchScope): Sequence<PsiClass> =
    JavaPsiFacade.getInstance(project).findClasses(owner, scope).asSequence().filter { type ->
        ProgressManager.checkCanceled()
        type !is KtLightElement<*, *>
    }

/**
 * The functions named [name] that the compiled Java class [type] declares, static or not, as a Kotlin call resolves
 * them through the class symbol. Only the class keeps the library origin: K2 reads each compiled Java method as Java
 * source. A class with any other origin, such as a workspace Java class, has none.
 */
internal fun KaSession.javaMethods(type: PsiClass, name: Name): Sequence<KaNamedFunctionSymbol> {
    val symbol = type.namedClassSymbol?.takeIf { it.origin == KaSymbolOrigin.JAVA_LIBRARY } ?: return emptySequence()
    return symbol.combinedDeclaredMemberScope.callables(name).filterIsInstance<KaNamedFunctionSymbol>()
}
