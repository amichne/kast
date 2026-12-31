@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.workspace.intellij.read

import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiEllipsisType
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.TypeConversionUtil
import io.github.amichne.kast.symbol.contract.DeclarationOverload
import io.github.amichne.kast.symbol.contract.DeclarationOverloadFacts
import io.github.amichne.kast.symbol.contract.DeclarationParameter
import io.github.amichne.kast.symbol.contract.DeclarationParameterArity
import io.github.amichne.kast.symbol.contract.DeclarationParameters
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypeParameter
import io.github.amichne.kast.symbol.contract.DeclarationVisibilityToCallers
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.javaInterop.asKaType
import org.jetbrains.kotlin.analysis.api.javaInterop.callableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeprecationLevel
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.deprecation
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * What tells [declaration] from another callable with its kind and name. Every adapter reads it here, so they give one
 * declaration the same overload. A declaration without a qualified name has none, because its position identifies it.
 *
 * In a library, a function has one, because it can have a key. Its class file gives the facts: the session of a
 * workspace file cannot read the source that the library attaches. A Java method gives the erased types of its
 * parameters, because the Kotlin types change with the annotations of each version of the library.
 */
fun KaSession.declarationOverload(
    declaration: PsiNamedElement,
    file: SymbolDiscoveryFileIdentity,
): DeclarationOverload =
    when (file) {
        is SymbolDiscoveryFileIdentity.Workspace -> workspaceOverload(declaration)
        is SymbolDiscoveryFileIdentity.External ->
            if (declaration.isBinaryDeclaration()) libraryOverload(declaration) else DeclarationOverload.Unstated
    }

private fun KaSession.libraryOverload(declaration: PsiNamedElement): DeclarationOverload =
    when (declaration) {
        is KtNamedFunction -> overloadOf(declaration.symbol, emptyList())
        is KtLightElement<*, *> -> DeclarationOverload.Unstated
        is PsiMethod -> if (declaration.isConstructor) DeclarationOverload.Unstated else declaration.erasedOverload()
        else -> DeclarationOverload.Unstated
    }

/** The overload that the class file of a Java method states, without the compiler. */
fun PsiMethod.erasedOverload(): DeclarationOverload =
    DeclarationOverload.ofJava(parameterList.parameters.map { it.type.erased(emptySet()).canonicalText })

/**
 * The type in the descriptor of the method. A parameter with `...` is an array there. A type parameter becomes its
 * first bound. The class file states the name of that bound, so this also holds when no library declares it. The
 * platform then takes `java.lang.Object`, which is the type of another method. [bounded] ends a cycle of a broken class
 * file.
 */
private fun PsiType.erased(bounded: Set<PsiTypeParameter>): PsiType =
    when (this) {
        is PsiArrayType -> componentType.erased(bounded).createArrayType()
        is PsiClassType -> {
            val parameter = resolve() as? PsiTypeParameter
            val bound = parameter?.extendsListTypes?.firstOrNull()
            if (parameter == null || bound == null || parameter in bounded) TypeConversionUtil.erasure(this)
            else bound.erased(bounded + parameter)
        }
        else -> TypeConversionUtil.erasure(this)
    }

private fun KaSession.workspaceOverload(declaration: PsiNamedElement): DeclarationOverload =
    when (declaration) {
        is KtNamedDeclaration -> overloadOf(declaration.symbol, emptyList())
        is PsiClass,
        is PsiEnumConstant -> DeclarationOverload.Unstated
        is PsiMethod ->
            if (declaration.bodiedConstant() == null)
                overloadOf(
                    declaration.callableSymbol ?: kotlinForm(declaration),
                    declaration.parameterList.parameters.toList(),
                )
            else DeclarationOverload.of(constantBodyMethod(declaration))
        // Kotlin reads a Java field and a record component as a property without a receiver.
        is PsiVariable -> DeclarationOverload.of(facts(parameters = DeclarationParameters.None))
        else -> DeclarationOverload.Unstated
    }

private fun KaSession.overloadOf(symbol: KaSymbol?, java: List<PsiParameter>): DeclarationOverload =
    when (val declared = (symbol as? KaValueParameterSymbol)?.generatedPrimaryConstructorProperty ?: symbol) {
        is KaEnumEntrySymbol -> DeclarationOverload.Unstated
        is KaFunctionSymbol,
        is KaVariableSymbol ->
            if (declared.hasLocalIdentity(this)) DeclarationOverload.Unstated
            else DeclarationOverload.of(callableFacts(declared, java))
        else -> DeclarationOverload.Unstated
    }

private fun KaSession.callableFacts(symbol: KaCallableSymbol, java: List<PsiParameter>): DeclarationOverloadFacts =
    DeclarationOverloadFacts(
        typeParameters = ownTypeParameters(symbol).map { typeParameter(it) },
        contexts = symbol.contextParameters.map { declarationType(it.returnType) },
        receiver =
            when (val receiver = symbol.receiverParameter) {
                null -> DeclarationReceiver.Absent
                else -> DeclarationReceiver.Present(declarationType(receiver.returnType))
            },
        parameters =
            if (symbol is KaFunctionSymbol)
                DeclarationParameters.Of(
                    symbol.valueParameters.mapIndexed { index, parameter ->
                        val type = declarationType(parameter.returnType)
                        parameter(
                            java.getOrNull(index)?.let { type.declaredAs(it.type.element()) } ?: type,
                            parameter.isVararg,
                        )
                    }
                )
            else DeclarationParameters.None,
        callers =
            if (isHidden(symbol)) DeclarationVisibilityToCallers.Hidden(declarationType(symbol.returnType))
            else DeclarationVisibilityToCallers.Callable,
    )

/** The plugin makes more than one instance of each level, and the class has no equality, so the names decide. */
private fun KaSession.isHidden(symbol: KaCallableSymbol): Boolean =
    symbol.deprecation?.level?.name == KaDeprecationLevel.HIDDEN.name

/** The compiler also gives a constructor the type parameters of its class, which are the same for each overload. */
private fun KaSession.ownTypeParameters(symbol: KaCallableSymbol): List<KaTypeParameterSymbol> {
    val inherited = (symbol.containingSymbol as? KaNamedClassSymbol)?.typeParameters.orEmpty().toSet()
    return symbol.typeParameters.filterNot(inherited::contains)
}

private fun KaSession.typeParameter(symbol: KaTypeParameterSymbol) =
    DeclarationTypeParameter.of(symbol.name.asString(), symbol.upperBounds.map { declarationType(it) })

/** The compiler has no symbol for a method that the body of an enum constant declares, but it reads each Java type. */
private fun KaSession.constantBodyMethod(method: PsiMethod): DeclarationOverloadFacts =
    facts(
        typeParameters =
            method.typeParameters.map { parameter ->
                DeclarationTypeParameter.of(
                    parameter.name.orEmpty(),
                    parameter.extendsListTypes.map { javaType(it, method) },
                )
            },
        parameters =
            DeclarationParameters.Of(
                method.parameterList.parameters.map { parameter ->
                    val type = parameter.type.element()
                    parameter(javaType(type, method).declaredAs(type), parameter.isVarArgs)
                }
            ),
    )

private fun PsiType.element(): PsiType = (this as? PsiEllipsisType)?.componentType ?: this

private fun KaSession.javaType(type: PsiType, position: PsiMember): DeclarationType =
    type.asKaType(position)?.let { declarationType(it) } ?: DeclarationType.Unresolved

private fun facts(
    typeParameters: List<DeclarationTypeParameter> = emptyList(),
    parameters: DeclarationParameters,
): DeclarationOverloadFacts =
    DeclarationOverloadFacts(
        typeParameters = typeParameters,
        contexts = emptyList(),
        receiver = DeclarationReceiver.Absent,
        parameters = parameters,
        callers = DeclarationVisibilityToCallers.Callable,
    )

private fun parameter(type: DeclarationType, vararg: Boolean) =
    DeclarationParameter(
        type,
        if (vararg) DeclarationParameterArity.VARARG else DeclarationParameterArity.SINGLE,
    )
