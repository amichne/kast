package io.github.amichne.kast.symbol.intellij.discovery

import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.symbol.contract.LibraryMember
import io.github.amichne.kast.symbol.contract.LibraryMemberKind
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * The compiled declarations of [member] in each library of [scope]. The attached source of a library is not one of
 * them, because no use in the workspace binds to it.
 */
internal fun compiledFunctions(
    project: Project,
    member: LibraryMember,
    scope: GlobalSearchScope,
): List<PsiNamedElement> =
    when (member.kind) {
        LibraryMemberKind.JAVA_METHOD ->
            JavaPsiFacade.getInstance(project)
                .findClasses(member.owner, scope)
                // The Java view of a Kotlin class. Its functions have the other kind.
                .filterNot { it is KtLightElement<*, *> }
                .flatMap { it.findMethodsByName(member.simpleName, false).toList() }
                .filterNot { it.isConstructor }
        LibraryMemberKind.FUNCTION ->
            KotlinTopLevelFunctionFqnNameIndex.get(member.qualifiedName, project, scope) +
                KotlinFullClassNameIndex.get(member.owner, project, scope).flatMap { owner ->
                    owner.declarations.filterIsInstance<KtNamedFunction>().filter { it.name == member.simpleName }
                }
    }.filter { it.isBinaryDeclaration() }
