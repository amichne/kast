package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinClassShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinPropertyShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasShortNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqNameUnsafe
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** What two modules see. A declaration can be in [own] and not in [other]. */
internal class Views(val own: GlobalSearchScope, val other: GlobalSearchScope)

/** What a file can name: its [text] without spaces, and the [inherited] names of the classes above its own classes. */
internal class NamedInFile(val text: String, val inherited: Set<String>) {
    companion object {
        fun of(file: PsiFile): NamedInFile =
            NamedInFile(
                file.text.filterNot { it.isWhitespace() || it == '`' },
                (PsiTreeUtil.collectElementsOfType(file, KtClassOrObject::class.java) +
                        PsiTreeUtil.collectElementsOfType(file, PsiClass::class.java))
                    .flatMapTo(hashSetOf()) { it.hierarchy() },
            )
    }
}

/** One use with the name that the source has for it, if any, and the declaration that it is for the reader. */
internal class UsedName(written: String?, val target: PsiElement?, val file: NamedInFile) {
    private val source: PsiNamedElement? = target?.source()

    /**
     * The members that the compiler makes, such as `copy`, are in no source: their target is the class. The name of an
     * alias in an import is written so too, and no other declaration can take its place.
     */
    private val isMadeMember: Boolean = source is KtClassOrObject && written != null && source.name != written

    val names: Set<String> = if (isMadeMember) setOfNotNull(written) else setOfNotNull(written, source?.name)

    /** The class of the member that the use is. */
    val owner: PsiNamedElement? = if (isMadeMember) source else source?.memberOwner()
}

/** What each module that compiles [file] sees. IntelliJ resolves the names in the file for [reader] only. */
internal class SourceReadings(private val project: Project, file: VirtualFile) {
    private val readingModule: Module? = IntellijProjectSourceMembership.reader(project, file)

    val reader: GlobalSearchScope? = readingModule?.visible()
    val others: List<GlobalSearchScope> =
        IntellijProjectSourceMembership.owners(project, file).filter { it != readingModule }.map { it.visible() }

    /**
     * Whether a name in the file can be another declaration for another module than [used], which it is for the reader:
     * the other module does not have the declaration, or it adds one that can take its place.
     */
    fun canDiffer(used: UsedName): Boolean = others.any { other ->
        when {
            reader == null -> true
            used.target == null ->
                Views(own = other, other = reader).differ(used) || Views(own = reader, other = other).differ(used)
            else -> isMissing(used.target, reader, other) || Views(own = other, other = reader).differ(used)
        }
    }

    /**
     * Whether [target] or a class above it can be another class for another module than for the reader, or declare
     * another one of the [members].
     */
    fun hierarchyCanDiffer(target: PsiElement?, members: Set<String>): Boolean {
        val named = target?.source()?.expanded()
        val above = named?.declaredAbove(members).orEmpty()
        return named != null && others.any { other -> twins(named, other).any { it.declaredAbove(members) != above } }
    }

    /** The class behind an alias. The type of a compiled alias has the whole name of its class. */
    private fun PsiNamedElement.expanded(): PsiNamedElement? {
        val type = (this as? KtTypeAlias)?.getTypeReference()
        val written = (type?.typeElement as? KtUserType)?.referenceExpression?.mainReference?.resolve()?.source()
        return when {
            type == null -> this
            written != null -> written.takeIf { it != this }?.expanded()
            reader == null -> null
            else -> JavaPsiFacade.getInstance(project).findClass(type.text.substringBefore('<'), reader)
        }
    }

    /**
     * Whether one of [views] has a declaration with [name] that the other one does not have, and that a use of [target]
     * can bind to. Two versions of a library declare the same function when its name and its parameters, with their
     * defaults, are equal.
     */
    fun hasOwnRival(views: Views, name: String, target: PsiElement?): Boolean =
        views.hasRival(name, target?.memberOwner()) { true }

    private fun Views.differ(used: UsedName): Boolean =
        used.names.any { name -> hasRival(name, used.owner) { it.isInReachOf(used.file) } }

    private fun Views.hasRival(
        name: String,
        owner: PsiNamedElement?,
        isInReach: (PsiNamedElement) -> Boolean,
    ): Boolean {
        val added = own.intersectWith(GlobalSearchScope.notScope(other))
        val rivals = declared(name, added).filter { isInReach(it) && it.rivals(owner) }
        val shared = if (rivals.isEmpty()) emptySet() else declared(name, other).mapTo(hashSetOf()) { it.signature() }
        return rivals.any { it.signature() !in shared }
    }

    /** The built-in types of Kotlin are in no module of the project. They are the same declarations for each one. */
    private fun isMissing(target: PsiElement, reader: GlobalSearchScope, other: GlobalSearchScope): Boolean =
        target.source()?.let { reader.sees(it) } == true && twins(target, other).isEmpty()

    /** The declarations of [scope] that are [target] there: the same source, or the same one of another version. */
    private fun twins(target: PsiElement, scope: GlobalSearchScope): List<PsiNamedElement> {
        val source = target.source()
        val name = source?.name
        return when {
            source == null || name == null -> emptyList()
            scope.sees(source) -> listOf(source)
            else -> source.signature().let { own -> declared(name, scope).filter { it.isTwin(source, own) } }
        }
    }

    private fun declared(name: String, scope: GlobalSearchScope): List<PsiNamedElement> {
        val java = PsiShortNamesCache.getInstance(project)
        val kotlin =
            KotlinFunctionShortNameIndex[name, project, scope] +
                KotlinPropertyShortNameIndex[name, project, scope] +
                KotlinClassShortNameIndex[name, project, scope] +
                KotlinTypeAliasShortNameIndex[name, project, scope]
        val inJava =
            java.getMethodsByName(name, scope).toList<PsiMember>() +
                java.getFieldsByName(name, scope) +
                java.getClassesByName(name, scope)
        return (kotlin + inJava.filterIsInstance<PsiNamedElement>().filter { it !is KtLightElement<*, *> }).filterNot {
            it.containingFile?.virtualFile?.extension == COMMON_METADATA
        }
    }

    private fun Module.visible(): GlobalSearchScope = getModuleWithDependenciesAndLibrariesScope(true)

    private fun GlobalSearchScope.sees(target: PsiElement): Boolean =
        target.containingFile?.virtualFile?.let(::contains) == true
}

/**
 * Whether this declaration is [source], with the signature [own], in another version of its library. A version can add
 * an alias to the class of the same name, or declare again in a built-in class what the class inherits.
 */
private fun PsiNamedElement.isTwin(source: PsiNamedElement, own: DeclaredSignature): Boolean {
    val signature = signature()
    return signature == own ||
        source is KtTypeAlias && this is PsiClass && qualifiedName == own.types.single()?.substringBefore('<') ||
        source.containingFile?.virtualFile?.extension == BUILT_INS &&
            signature.receiver == own.receiver &&
            signature.types == own.types &&
            memberOwner()?.className() in source.memberOwner()?.hierarchy().orEmpty()
}

/**
 * Whether a use of a member of [owner] in one module can be this declaration in another one. A member wins over a
 * declaration outside its class, so only a member of a class above or below its own can take its place.
 */
private fun PsiNamedElement.rivals(owner: PsiNamedElement?): Boolean {
    val own = memberOwner()
    return when {
        owner == null -> true
        own == null -> false
        else -> own.className() in owner.hierarchy() || owner.className() in own.hierarchy()
    }
}

/** The class of a member. A constructor and a nested class are used by the name of a class, as at the top level. */
private fun PsiElement.memberOwner(): PsiNamedElement? =
    when (this) {
        is KtConstructor<*> -> null
        is KtCallableDeclaration -> containingClassOrObject
        is PsiClass -> null
        is PsiMethod -> containingClass?.takeUnless { isConstructor }
        is PsiMember -> containingClass
        else -> null
    }

/** The declaration in source that this one stands for. A constructor and a companion stand for their class. */
internal fun PsiElement.source(): PsiNamedElement? =
    when (this) {
        is KtLightElement<*, *> -> kotlinOrigin?.source()
        is KtConstructor<*> -> getContainingClassOrObject()
        is KtObjectDeclaration -> if (isCompanion()) containingClassOrObject else this
        is PsiMethod -> if (isConstructor) containingClass else this
        is PsiNamedElement -> this
        else -> null
    }

/**
 * Whether [file] can use this declaration with its simple name. A member needs a receiver only, of a type that the file
 * can have: a private, a local or an anonymous class and an internal class of a library are no such types. A nested
 * class needs the name of its outer class or a supertype that has it. Each other declaration is in a package that the
 * file names, in its own package or in an import, or in one that each Kotlin or Java file imports.
 */
private fun PsiNamedElement.isInReachOf(file: NamedInFile): Boolean {
    val declaration = source()
    val outer =
        when (declaration) {
            is KtClassOrObject -> declaration.containingClassOrObject
            is PsiClass -> declaration.containingClass
            else -> null
        }
    val declaredIn = declaration?.packageName()
    val owner = declaration?.memberOwner()
    return when {
        declaration == null -> true
        owner != null -> !owner.isHidden()
        outer != null -> outer.name?.let(file.text::contains) != false || outer.className() in file.inherited
        else -> declaredIn == null || declaredIn in IMPORTED_BY_DEFAULT || declaredIn in file.text
    }
}

private fun PsiNamedElement.isHidden(): Boolean =
    when (this) {
        is KtClassOrObject ->
            generateSequence(this) { it.containingClassOrObject }
                .any { level ->
                    level.fqName == null ||
                        level.hasModifier(KtTokens.PRIVATE_KEYWORD) ||
                        level.hasModifier(KtTokens.INTERNAL_KEYWORD) && level.containingKtFile.isCompiled
                }
        is PsiClass ->
            generateSequence(this) { it.containingClass }
                .any { it.qualifiedName == null || it.hasModifierProperty(PsiModifier.PRIVATE) }
        else -> false
    }

private fun PsiNamedElement.packageName(): String? =
    when (this) {
        is KtDeclaration -> containingKtFile.packageFqName.asString()
        is PsiClass -> qualifiedName?.substringBeforeLast('.', "")
        else -> null
    }

/** The declarations of a library for all platforms. The JVM compiler reads the class files of the JVM library. */
private const val COMMON_METADATA = "kotlin_metadata"

/** The classes that Kotlin itself defines, such as `kotlin.String`. */
private const val BUILT_INS = "kotlin_builtins"

/** The packages that the Kotlin and the Java compilers import into each file. */
private val IMPORTED_BY_DEFAULT =
    setOf(
        "java.lang",
        "kotlin",
        "kotlin.annotation",
        "kotlin.collections",
        "kotlin.comparisons",
        "kotlin.io",
        "kotlin.jvm",
        "kotlin.ranges",
        "kotlin.sequences",
        "kotlin.text",
    )

/** The name of this class for the JVM: `kotlin.collections.List` and `java.util.List` are one class there. */
private fun PsiNamedElement.className(): String? =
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
private fun PsiNamedElement.hierarchy(): Set<String> =
    withClassesAbove().mapNotNullTo(hashSetOf(ANY)) { it.className() }

/** The names of [hierarchy], and each method there with one of the names in [members]. */
private fun PsiNamedElement.declaredAbove(members: Set<String>): Set<String> =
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

/**
 * What decides if a use can bind to a declaration, and what the use then is. [types] are the parameters of a function
 * or the type of an alias. [header] has the rest that a caller sees: the names and the defaults of the parameters, the
 * type parameters, the result and the modifiers. Two files can write different classes with one name, so [meant] has
 * the classes behind the types.
 */
private data class DeclaredSignature(
    val name: String?,
    val receiver: String? = null,
    val types: List<String?> = emptyList(),
    val header: List<String?> = emptyList(),
    val meant: List<String> = emptyList(),
)

private fun PsiNamedElement.signature(): DeclaredSignature =
    when (this) {
        is KtCallableDeclaration ->
            DeclaredSignature(
                name = fqName?.asString(),
                receiver = receiverTypeReference?.text,
                types = valueParameters.map { it.typeReference?.text },
                header =
                    valueParameters.map { "${it.name} ${it.isVarArg} ${it.hasDefaultValue()}" } +
                        typeParameterList?.text +
                        typeConstraintList?.text +
                        typeReference?.text +
                        CALL_MODIFIERS.filter(::hasModifier).joinToString(" ") { it.value },
                meant =
                    (listOf(receiverTypeReference) +
                            valueParameters.map { it.typeReference } +
                            typeParameterList +
                            typeConstraintList +
                            typeReference)
                        .flatMap { it.meantClasses(emptySet()) } + listOfNotNull(inferredIn()),
            )
        is KtTypeAlias ->
            DeclaredSignature(
                fqName?.asString(),
                types = listOf(getTypeReference()?.text),
                meant = getTypeReference().meantClasses(setOf(this)),
            )
        is KtNamedDeclaration -> DeclaredSignature(fqName?.asString())
        is PsiClass -> DeclaredSignature(qualifiedName)
        is PsiMethod ->
            DeclaredSignature(
                name = "${containingClass?.qualifiedName}.$name",
                types = parameterList.parameters.map { it.type.canonicalText },
                header =
                    listOf(typeParameterList?.text, returnType?.canonicalText) +
                        JAVA_MODIFIERS.filter(::hasModifierProperty),
            )
        is PsiMember -> DeclaredSignature("${containingClass?.qualifiedName}.$name")
        else -> DeclaredSignature(name)
    }

/**
 * The whole name of each class that this part of a declaration in source writes, with each alias replaced by what it
 * stands for. A name that has no declaration is equal in its own file only. Compiled code writes the whole names.
 */
private fun KtElement?.meantClasses(open: Set<KtTypeAlias>): List<String> =
    if (this == null || containingKtFile.isCompiled) emptyList()
    else
        PsiTreeUtil.collectElementsOfType(this, KtUserType::class.java)
            .filter { it.parent !is KtUserType }
            .flatMap { it.meantBy(open) }

private fun KtUserType.meantBy(open: Set<KtTypeAlias>): List<String> =
    when (val meant = referenceExpression?.mainReference?.resolve()?.source()) {
        null -> listOf("$text in ${containingKtFile.virtualFilePath}")
        in open -> emptyList()
        is KtTypeAlias ->
            if (meant.containingKtFile.isCompiled) listOfNotNull(meant.getTypeReference()?.text)
            else meant.getTypeReference().meantClasses(open + meant)
        else -> listOfNotNull(meant.className())
    }

/** The file of a declaration in source that leaves its result to the compiler: no other file proves an equal result. */
private fun KtCallableDeclaration.inferredIn(): String? =
    containingKtFile.virtualFilePath.takeIf {
        !containingKtFile.isCompiled && typeReference == null && !(this is KtNamedFunction && hasBlockBody())
    }

/** The modifiers that decide which code can call a declaration, and in which form. */
private val CALL_MODIFIERS =
    listOf(
        KtTokens.PRIVATE_KEYWORD,
        KtTokens.PROTECTED_KEYWORD,
        KtTokens.INTERNAL_KEYWORD,
        KtTokens.OPERATOR_KEYWORD,
        KtTokens.INFIX_KEYWORD,
    )

private val JAVA_MODIFIERS = listOf(PsiModifier.PUBLIC, PsiModifier.PROTECTED, PsiModifier.PRIVATE, PsiModifier.STATIC)
