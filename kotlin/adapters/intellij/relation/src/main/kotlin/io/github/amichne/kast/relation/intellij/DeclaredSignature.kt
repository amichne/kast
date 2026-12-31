package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtUserType

/**
 * What decides if a use can bind to a declaration, and what the use then is. [types] are the parameters of a function
 * or the type of an alias. [header] has the rest that a caller sees: the names and the defaults of the parameters, the
 * type parameters, the result and the modifiers. Two files can write different classes with one name, so [meant] has
 * the classes behind the types.
 */
internal data class DeclaredSignature(
    val name: String?,
    val receiver: String? = null,
    val types: List<String?> = emptyList(),
    val header: List<String?> = emptyList(),
    val meant: List<String> = emptyList(),
)

internal fun PsiNamedElement.signature(): DeclaredSignature =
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
                    (deciding() + listOfNotNull(typeReference)).flatMap { it.meantClasses(emptySet()) } +
                        listOfNotNull(inferredIn()),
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

/** The parts of this declaration with the types that decide which calls it accepts. */
internal fun KtCallableDeclaration.deciding(): List<KtElement> =
    listOfNotNull(receiverTypeReference, typeParameterList, typeConstraintList) +
        valueParameters.mapNotNull { it.typeReference }

/** Each type in this part of a declaration, with the arguments of a type and without the outer names of one. */
internal fun KtElement.writtenTypes(): List<KtUserType> =
    PsiTreeUtil.collectElementsOfType(this, KtUserType::class.java).filter { it.parent !is KtUserType }

internal fun KtUserType.declared(): PsiNamedElement? = referenceExpression?.mainReference?.resolve()?.source()

/**
 * The whole name of each class that this part of a declaration in source writes, with each alias replaced by what it
 * stands for. A name that has no declaration is equal in its own file only. Compiled code writes the whole names.
 */
private fun KtElement?.meantClasses(open: Set<KtTypeAlias>): List<String> =
    if (this == null || containingKtFile.isCompiled) emptyList() else writtenTypes().flatMap { it.meantBy(open) }

private fun KtUserType.meantBy(open: Set<KtTypeAlias>): List<String> =
    when (val meant = declared()) {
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
