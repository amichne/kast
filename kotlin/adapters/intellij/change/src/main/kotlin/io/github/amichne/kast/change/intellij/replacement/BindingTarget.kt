@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.change.intellij.replacement

import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiElement
import io.github.amichne.kast.change.contract.replacement.CounterpartOffset
import io.github.amichne.kast.change.contract.replacement.RewrittenSource
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.workspace.intellij.read.declarationType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaBackingFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.psi.KtFile

/** The declaration that a name selects, in a form that both texts of a file share. */
internal sealed interface BindingTarget {
    /** A declaration in source. [offset] is its start in the text before the change. */
    data class Source(val path: String, val offset: Int, val constructor: Boolean) : BindingTarget

    data class Named(val name: String) : BindingTarget

    data class Callable(
        val name: String,
        val receiver: List<DeclarationType>,
        val parameters: List<DeclarationType>,
    ) : BindingTarget

    data class Parameter(val owner: BindingTarget, val name: String) : BindingTarget

    /** Kast has no identity for the declaration, so two of them prove nothing. */
    class Unidentified : BindingTarget
}

/** Where the declarations of one text of [file] start in the text before the change. */
internal sealed interface BindingText {
    val file: KtFile

    fun source(element: PsiElement, constructor: Boolean): BindingTarget

    data class Original(override val file: KtFile) : BindingText {
        override fun source(element: PsiElement, constructor: Boolean): BindingTarget =
            BindingTarget.Source(element.path(), element.textRange.startOffset, constructor)
    }

    /** [file] exists only in memory. A name in it can also select a declaration of another file. */
    data class Rewritten(override val file: KtFile, val original: KtFile, val source: RewrittenSource) : BindingText {
        override fun source(element: PsiElement, constructor: Boolean): BindingTarget {
            val start = element.textRange.startOffset
            return if (element.containingFile !== file) BindingTarget.Source(element.path(), start, constructor)
            else
                when (val offset = source.originalOffset(start)) {
                    is CounterpartOffset.At -> BindingTarget.Source(original.path(), offset.offset, constructor)
                    CounterpartOffset.Absent -> BindingTarget.Unidentified()
                }
        }
    }
}

internal fun KaSession.bindingTarget(symbol: KaSymbol, text: BindingText): BindingTarget {
    val source = symbol.psi?.takeIf { it.isSource() }
    return if (source == null) compiledTarget(symbol, text) else text.source(source, symbol is KaConstructorSymbol)
}

private fun KaSession.compiledTarget(symbol: KaSymbol, text: BindingText): BindingTarget =
    when (symbol) {
        is KaPackageSymbol -> BindingTarget.Named(symbol.fqName.asString())
        is KaClassLikeSymbol -> named(symbol.classId?.asString())
        is KaBackingFieldSymbol -> bindingTarget(symbol.owningProperty, text)
        is KaReceiverParameterSymbol -> bindingTarget(symbol.owningCallableSymbol, text)
        is KaSyntheticJavaPropertySymbol -> bindingTarget(symbol.javaGetterSymbol, text)
        is KaConstructorSymbol -> callable(symbol.containingClassId?.asString(), symbol)
        is KaValueParameterSymbol -> parameter(symbol, text)
        is KaTypeParameterSymbol -> parameter(symbol, text)
        is KaCallableSymbol -> callable(symbol.callableId?.toString(), symbol)
        else -> BindingTarget.Unidentified()
    }

/** A parameter in compiled code has no name of its own, so its declaration and its name identify it. */
private fun KaSession.parameter(symbol: KaNamedSymbol, text: BindingText): BindingTarget =
    when (val owner = symbol.containingSymbol) {
        null -> BindingTarget.Unidentified()
        else -> BindingTarget.Parameter(bindingTarget(owner, text), symbol.name.asString())
    }

private fun named(name: String?): BindingTarget =
    if (name == null) BindingTarget.Unidentified() else BindingTarget.Named(name)

private fun KaSession.callable(name: String?, symbol: KaCallableSymbol): BindingTarget =
    if (name == null) BindingTarget.Unidentified()
    else
        BindingTarget.Callable(
            name,
            listOfNotNull(symbol.receiverParameter?.returnType).map { declarationType(it) },
            if (symbol is KaFunctionSymbol) symbol.valueParameters.map { declarationType(it.returnType) }
            else emptyList(),
        )

private fun PsiElement.isSource(): Boolean {
    val file = containingFile
    return this !is PsiCompiledElement && file != null && (file as? KtFile)?.isCompiled != true
}

private fun PsiElement.path(): String = containingFile.viewProvider.virtualFile.path
