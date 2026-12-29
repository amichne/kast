package io.github.amichne.kast.symbol.intellij.discovery

import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.DeclarationOverload
import io.github.amichne.kast.symbol.contract.LibraryMember
import io.github.amichne.kast.symbol.contract.LibraryMemberKind
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import io.github.amichne.kast.workspace.intellij.read.erasedOverload
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** What the libraries of a build declare under the name of one function. */
internal sealed interface CompiledFunctions {
    data class Declared(val functions: List<PsiNamedElement>) : CompiledFunctions

    /**
     * One version of a library declares the function in Java and another version in Kotlin. A key names the function in
     * one of the languages, so the uses of the functions with that key are not all uses.
     */
    data object InTwoLanguages : CompiledFunctions
}

/**
 * The compiled declarations that [key] can mean in each library of [scope]. The attached source of a library is not one
 * of them, because no use in the workspace binds to it.
 */
internal fun compiledFunctions(
    project: Project,
    key: DeclarationKey.Library,
    scope: GlobalSearchScope,
): CompiledFunctions {
    val member = key.member
    val libraries = CompiledLibraries(project, scope)
    val functions =
        when (member.kind) {
            LibraryMemberKind.JAVA_METHOD -> libraries.javaMethods(member.owner, member.simpleName)
            LibraryMemberKind.FUNCTION -> libraries.kotlinFunctions(member)
        }.filter { it.isBinaryDeclaration() }
    val otherLanguage =
        when (member.kind) {
            LibraryMemberKind.JAVA_METHOD ->
                libraries.javaViewsOfKotlin(member.owner, member.simpleName) +
                    libraries.functionsWithCompanion(member.owner, member.simpleName)
            LibraryMemberKind.FUNCTION ->
                functions
                    .filterIsInstance<KtNamedFunction>()
                    .flatMap { it.namesInJava() + it.nameInTheClassAround() }
                    .distinct()
                    .flatMap { (owner, name) -> libraries.javaMethods(owner, name) }
        }.filter(libraries::contain)
    return if (functions.isNotEmpty() && otherLanguage.isNotEmpty()) CompiledFunctions.InTwoLanguages
    else CompiledFunctions.Declared(functions.thatCanHave(key))
}

/**
 * A class file states the parameters of each Java method, so an overload with other parameters is no copy of the
 * function. The compiler gives some overloads no identity, such as `remove(int)` of a list, and no search needs them.
 * Without a match each overload stays, because the answer names them. Only the compiler can read a Kotlin signature.
 */
private fun List<PsiNamedElement>.thatCanHave(key: DeclarationKey.Library): List<PsiNamedElement> =
    when (key.member.kind) {
        LibraryMemberKind.JAVA_METHOD ->
            filterIsInstance<PsiMethod>().filter { it.states(key.signature) }.ifEmpty { this }
        LibraryMemberKind.FUNCTION -> this
    }

private fun PsiMethod.states(signature: String): Boolean =
    when (val overload = erasedOverload()) {
        is DeclarationOverload.JavaErased -> overload.text == signature
        is DeclarationOverload.Stated,
        DeclarationOverload.Unstated -> false
    }

private class CompiledLibraries(private val project: Project, private val scope: GlobalSearchScope) {
    /** The scope also has the source of the workspace, which can declare the class of a library in Kotlin. */
    fun contain(element: PsiElement): Boolean =
        element.containingFile?.virtualFile?.let {
            IntellijProjectSourceMembership.isCompiledLibraryFile(project, it)
        } == true

    fun javaMethods(owner: String, name: String): List<PsiMethod> =
        methods(owner, name).filterNot { it is KtLightElement<*, *> || it.isConstructor }

    /** The Java view of a Kotlin function, or of the getter or setter of a property. */
    fun javaViewsOfKotlin(owner: String, name: String): List<PsiMethod> =
        methods(owner, name).filter { it is KtLightElement<*, *> }

    fun kotlinFunctions(member: LibraryMember): List<KtNamedFunction> =
        KotlinTopLevelFunctionFqnNameIndex.get(member.qualifiedName, project, scope) +
            classes(member.owner).flatMap { it.functions(member.simpleName) }

    /** The functions of a Kotlin class and of its companion, which can take the place of a static method. */
    fun functionsWithCompanion(owner: String, name: String): List<KtNamedFunction> =
        classes(owner)
            .flatMap { listOf(it) + (it as? KtClass)?.companionObjects.orEmpty() }
            .flatMap { it.functions(name) }

    private fun classes(name: String): Collection<KtClassOrObject> = KotlinFullClassNameIndex.get(name, project, scope)

    private fun KtClassOrObject.functions(name: String): List<KtNamedFunction> =
        declarations.filterIsInstance<KtNamedFunction>().filter { it.name == name }

    private fun methods(owner: String, name: String): List<PsiMethod> =
        JavaPsiFacade.getInstance(project).findClasses(owner, scope).flatMap {
            it.findMethodsByName(name, false).toList()
        }
}

/** Java names a top-level function by the class of its file, and the older version is that class. */
private fun KtNamedFunction.namesInJava(): List<Pair<String, String>> =
    toLightMethods().mapNotNull { view -> view.containingClass?.qualifiedName?.let { it to view.name } }

/**
 * A `@JvmName` can hide the name that the older version has, as in `@JvmName("-deprecated_dispatcher") fun
 * dispatcher()`. A static method of the older class is a function of the companion.
 */
private fun KtNamedFunction.nameInTheClassAround(): List<Pair<String, String>> {
    val owner = containingClassOrObject
    val outer = if (owner is KtObjectDeclaration && owner.isCompanion()) owner.containingClassOrObject else null
    return listOfNotNull(owner, outer).mapNotNull { it.fqName?.asString() }.map { it to name.orEmpty() }
}
