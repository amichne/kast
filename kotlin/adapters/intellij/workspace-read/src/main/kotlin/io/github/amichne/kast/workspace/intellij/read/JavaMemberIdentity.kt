@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.workspace.intellij.read

import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiEnumConstantInitializer
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiType
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignatureFailure
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.combinedDeclaredMemberScope
import org.jetbrains.kotlin.analysis.api.javaInterop.asKaType
import org.jetbrains.kotlin.analysis.api.javaInterop.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.name.Name

/**
 * How the compiler identifies one Java declaration. Two members have no symbol that the Analysis API finds from their
 * source: a record component, and a member that the body of an enum constant declares.
 */
sealed interface JavaMemberIdentity {
    /** The declaration has its own compiler symbol, or it is no Java member. */
    data object OfSymbol : JavaMemberIdentity

    data class Proven(
        val kind: CompilerSymbolKind,
        val qualifiedIdentity: String,
        val signature: CanonicalCompilerSignature,
    ) : JavaMemberIdentity

    /** The compiler gives no type for a part of the signature. */
    data object Unavailable : JavaMemberIdentity
}

/**
 * The one identity of [declaration] for each read of it. A record component is a property, as Kotlin reads it. A member
 * of a constant's body has the name `<enum>.<constant>.<member>`, as a member of a Kotlin enum entry has.
 */
fun KaSession.javaMemberIdentity(declaration: PsiNamedElement): JavaMemberIdentity =
    when (declaration) {
        is PsiRecordComponent -> componentIdentity(declaration)
        is PsiMethod ->
            when (val constant = declaration.bodiedConstant()) {
                null -> JavaMemberIdentity.OfSymbol
                else -> bodyMethodIdentity(constant, declaration)
            }
        is PsiField ->
            when (val constant = declaration.bodiedConstant()) {
                null -> JavaMemberIdentity.OfSymbol
                else -> bodyFieldIdentity(constant, declaration)
            }
        else -> JavaMemberIdentity.OfSymbol
    }

/** The enum constant whose body declares this member, or null for each other member. */
fun PsiMember.bodiedConstant(): PsiEnumConstant? = (containingClass as? PsiEnumConstantInitializer)?.enumConstant

/** The accessor of a record component, which the compiler knows whether the record writes it or not. */
fun KaSession.recordAccessor(component: PsiRecordComponent): KaNamedFunctionSymbol? =
    component.containingClass
        ?.namedClassSymbol
        ?.combinedDeclaredMemberScope
        ?.callables(Name.identifier(component.name))
        ?.filterIsInstance<KaNamedFunctionSymbol>()
        ?.singleOrNull { it.valueParameters.isEmpty() }

private fun KaSession.componentIdentity(component: PsiRecordComponent): JavaMemberIdentity {
    val owner = component.containingClass?.qualifiedName ?: return JavaMemberIdentity.Unavailable
    val type = recordAccessor(component)?.returnType ?: return JavaMemberIdentity.Unavailable
    return property("$owner.${component.name}", type.toString())
}

private fun KaSession.bodyMethodIdentity(constant: PsiEnumConstant, method: PsiMethod): JavaMemberIdentity {
    val owner = constant.qualifiedName() ?: return JavaMemberIdentity.Unavailable
    val identity = "$owner.${method.name}"
    val parameters = method.parameterList.parameters.map { typeName(it.type, method) }
    if (null in parameters) return JavaMemberIdentity.Unavailable
    return proven(
        CompilerSymbolKind.FUNCTION,
        identity,
        CanonicalCompilerSignature.function(
            rawQualifiedIdentity = identity,
            rawReceiverType = null,
            rawContextReceiverTypes = emptyList(),
            rawValueParameterTypes = parameters.filterNotNull(),
            rawTypeParameterCount = method.typeParameters.size,
        ),
    )
}

private fun KaSession.bodyFieldIdentity(constant: PsiEnumConstant, field: PsiField): JavaMemberIdentity {
    val owner = constant.qualifiedName() ?: return JavaMemberIdentity.Unavailable
    val type = typeName(field.type, field) ?: return JavaMemberIdentity.Unavailable
    return property("$owner.${field.name}", type)
}

private fun PsiEnumConstant.qualifiedName(): String? = containingClass?.qualifiedName?.let { "$it.$name" }

private fun KaSession.typeName(type: PsiType, position: PsiMember): String? = type.asKaType(position)?.toString()

/** Kotlin reads a component and a field as a property without a receiver or a context. */
private fun property(identity: String, type: String): JavaMemberIdentity =
    proven(
        CompilerSymbolKind.PROPERTY,
        identity,
        CanonicalCompilerSignature.property(
            rawQualifiedIdentity = identity,
            rawReceiverType = null,
            rawContextReceiverTypes = emptyList(),
            rawReturnType = type,
        ),
    )

private fun proven(
    kind: CompilerSymbolKind,
    identity: String,
    signature: Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure>,
): JavaMemberIdentity =
    when (signature) {
        is Refinement.Refined -> JavaMemberIdentity.Proven(kind, identity, signature.value)
        is Refinement.Rejected -> JavaMemberIdentity.Unavailable
    }
