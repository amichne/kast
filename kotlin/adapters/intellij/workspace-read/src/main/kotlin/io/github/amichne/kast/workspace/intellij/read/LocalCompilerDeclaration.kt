@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.workspace.intellij.read

import com.intellij.psi.PsiElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignatureFailure
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddress
import io.github.amichne.kast.symbol.contract.LocalDeclarationKind
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.symbol.contract.LocalPropertyMutability
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Whether the compiler gives this declaration no qualified name. A declaration in a function has none, and so has each
 * declaration, at any depth, in a local class or in an anonymous object.
 */
fun KaSymbol.hasLocalIdentity(session: KaSession): Boolean =
    with(session) {
        generateSequence(this@hasLocalIdentity) { it.containingSymbol }
            .any { it.location == KaSymbolLocation.LOCAL || it is KaAnonymousObjectSymbol }
    }

/**
 * A declaration without a qualified name that its place in the source identifies. The symbol, relation and source
 * adapters read the same facts from here, so they give one declaration the same identity.
 */
sealed interface LocalCompilerDeclaration {
    val symbol: KaSymbol

    val kind: LocalDeclarationKind

    /** Each type that the compiler must know before [signature] is a proof. */
    val types: Sequence<KaType>

    val typeParameterCount: Int

    fun signature(
        address: LocalDeclarationAddress
    ): Refinement<CanonicalCompilerSignature, CanonicalCompilerSignatureFailure>

    companion object {
        /** Only a declaration that the source writes has a place there; a generated `copy` or constructor has none. */
        fun of(symbol: KaSymbol): Refinement<LocalCompilerDeclaration, LocalDeclarationProjectionFailure> {
            val source = symbol.psi
            return when (symbol) {
                is KaAnonymousObjectSymbol -> LocalObjectLiteral(symbol).takeWritten(source.isObjectLiteral())
                is KaNamedClassSymbol -> LocalClass(symbol).takeWritten(source is KtClass && source.name != null)
                is KaConstructorSymbol -> LocalConstructor(symbol).takeWritten(source is KtConstructor<*>)
                is KaNamedFunctionSymbol ->
                    LocalFunction(symbol).takeWritten(source is KtNamedFunction && source.name != null)
                is KaLocalVariableSymbol -> LocalVariable(symbol).takeWritten(source is KtProperty && source.isLocal)
                is KaKotlinPropertySymbol -> LocalVariable(symbol).takeWritten(source.isMemberProperty())
                else -> Refinement.Rejected(LocalDeclarationProjectionFailure.UnsupportedDeclaration)
            }
        }
    }
}

private fun LocalCompilerDeclaration.takeWritten(
    written: Boolean
): Refinement<LocalCompilerDeclaration, LocalDeclarationProjectionFailure> =
    if (written) Refinement.Refined(this)
    else Refinement.Rejected(LocalDeclarationProjectionFailure.UnsupportedDeclaration)

private fun PsiElement?.isObjectLiteral(): Boolean = this is KtObjectDeclaration && isObjectLiteral()

private fun PsiElement?.isMemberProperty(): Boolean =
    (this is KtProperty && !isLocal) || (this is KtParameter && hasValOrVar())

private class LocalObjectLiteral(override val symbol: KaAnonymousObjectSymbol) : LocalCompilerDeclaration {
    override val kind = LocalDeclarationKind.ANONYMOUS_OBJECT
    override val types
        get() = symbol.superTypes.asSequence()

    override val typeParameterCount = 0

    override fun signature(address: LocalDeclarationAddress) =
        CanonicalCompilerSignature.anonymousObject(address, symbol.superTypes.map { it.toString() })
}

private class LocalClass(override val symbol: KaNamedClassSymbol) : LocalCompilerDeclaration {
    override val kind = LocalDeclarationKind.CLASS
    override val types
        get() = symbol.superTypes.asSequence()

    override val typeParameterCount
        get() = symbol.typeParameters.size

    override fun signature(address: LocalDeclarationAddress) =
        CanonicalCompilerSignature.localClass(address, symbol.superTypes.map { it.toString() })
}

/** The class declares the type parameters of a constructor, so its signature has none. */
private class LocalConstructor(override val symbol: KaConstructorSymbol) : LocalCompilerDeclaration {
    override val kind = LocalDeclarationKind.CONSTRUCTOR
    override val types
        get() = symbol.callableTypes()

    override val typeParameterCount = 0

    override fun signature(address: LocalDeclarationAddress) = symbol.callableSignature(address, typeParameterCount)
}

private class LocalFunction(override val symbol: KaNamedFunctionSymbol) : LocalCompilerDeclaration {
    override val kind = LocalDeclarationKind.FUNCTION
    override val types
        get() = symbol.callableTypes() + symbol.typeParameters.asSequence().flatMap { it.upperBounds.asSequence() }

    override val typeParameterCount
        get() = symbol.typeParameters.size

    override fun signature(address: LocalDeclarationAddress) = symbol.callableSignature(address, typeParameterCount)
}

private class LocalVariable(override val symbol: KaVariableSymbol) : LocalCompilerDeclaration {
    override val kind = LocalDeclarationKind.PROPERTY
    override val types
        get() = sequenceOf(symbol.returnType)

    override val typeParameterCount = 0

    override fun signature(address: LocalDeclarationAddress) =
        CanonicalCompilerSignature.localProperty(
            address,
            symbol.returnType.toString(),
            if (symbol.isVal) LocalPropertyMutability.VAL else LocalPropertyMutability.VAR,
        )
}

private fun KaFunctionSymbol.callableTypes(): Sequence<KaType> =
    sequenceOf(returnType) +
        listOfNotNull(receiverParameter?.returnType).asSequence() +
        contextReceivers.asSequence().map { it.type } +
        valueParameters.asSequence().map { it.returnType }

private fun KaFunctionSymbol.callableSignature(address: LocalDeclarationAddress, typeParameterCount: Int) =
    CanonicalCompilerSignature.localFunction(
        address = address,
        rawReceiverType = receiverParameter?.returnType?.toString(),
        rawContextReceiverTypes = contextReceivers.map { it.type.toString() },
        rawValueParameterTypes = valueParameters.map { it.returnType.toString() },
        rawTypeParameterCount = typeParameterCount,
        rawReturnType = returnType.toString(),
    )
