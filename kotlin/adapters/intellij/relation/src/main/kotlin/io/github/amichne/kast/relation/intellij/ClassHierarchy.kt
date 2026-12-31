package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.InheritanceUtil
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.name.FqNameUnsafe
import org.jetbrains.kotlin.psi.KtClassOrObject

/** The name of this class for the JVM: `kotlin.collections.List` and `java.util.List` are one class there. */
internal fun PsiNamedElement.className(): String? =
    when (this) {
        is KtClassOrObject -> fqName?.asString()
        is PsiClass -> qualifiedName
        else -> null
    }?.jvmName()

private fun String.jvmName(): String =
    JavaToKotlinClassMap.mapKotlinToJava(FqNameUnsafe(this))?.asSingleFqName()?.asString() ?: this

/** The class above each other one. A built-in class does not name it. */
private const val ANY = "java.lang.Object"

/** The names of this class and of each class above it. */
internal fun PsiNamedElement.hierarchy(): Set<String> =
    withClassesAbove().mapNotNullTo(hashSetOf(ANY)) { it.className() }

/** The names of [hierarchy], and each method there with one of the names in [members]. */
internal fun PsiNamedElement.declaredAbove(members: Set<String>): Set<String> =
    hierarchy() +
        withClassesAbove().flatMap { above ->
            members
                .flatMap { name -> above.javaView()?.findMethodsByName(name, false).orEmpty().toList() }
                .map { "${above.className()}.${it.signature()}" }
        }

private fun PsiNamedElement.withClassesAbove(): Collection<PsiNamedElement> {
    val java = javaView()
    val above =
        if (java == null && this is KtClassOrObject) builtInSupers()
        else java?.let(InheritanceUtil::getSuperClasses).orEmpty()
    return above + this
}

private fun PsiNamedElement.javaView(): PsiClass? = if (this is KtClassOrObject) toLightClass() else this as? PsiClass

/** The classes above a built-in class of Kotlin, which has no view for Java. One file declares each of them. */
private fun KtClassOrObject.builtInSupers(): Collection<PsiNamedElement> {
    val declared =
        containingKtFile.declarations.filterIsInstance<KtClassOrObject>().associateBy { it.fqName?.asString() }
    val found = linkedSetOf<KtClassOrObject>()
    val open = ArrayDeque(listOf(this))
    while (open.isNotEmpty()) {
        val names = open.removeFirst().superTypeListEntries.mapNotNull { it.typeReference?.text?.substringBefore('<') }
        names.mapNotNull(declared::get).filter(found::add).forEach(open::add)
    }
    return found
}
