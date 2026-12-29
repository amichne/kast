package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

/** Tells a stored Java overload from a Kotlin one, which starts with a bracket, a colon or `context[`. */
private const val JAVA_MARK = "java"

/** What a callable takes between its parentheses. */
sealed interface DeclarationParameters {
    data class Of(val values: List<DeclarationParameter>) : DeclarationParameters

    /** A property has no parameter list. */
    data object None : DeclarationParameters
}

/** Whether source can still call the declaration. */
sealed interface DeclarationVisibilityToCallers {
    data object Callable : DeclarationVisibilityToCallers

    /**
     * `@Deprecated` with the level `HIDDEN` keeps the declaration for compiled code only. Kotlin then permits a second
     * declaration that differs only in its type, so [type] tells the two apart.
     */
    data class Hidden(val type: DeclarationType) : DeclarationVisibilityToCallers
}

/** Every compiler fact that can tell one callable from another with the same kind and name. */
data class DeclarationOverloadFacts(
    val typeParameters: List<DeclarationTypeParameter>,
    val contexts: List<DeclarationType>,
    val receiver: DeclarationReceiver,
    val parameters: DeclarationParameters,
    val callers: DeclarationVisibilityToCallers,
)

enum class DeclarationOverloadFailure {
    MALFORMED
}

/** The part of the identity of a callable that its kind and name do not state. */
sealed interface DeclarationOverload {
    /** The declaration is no callable, or the compiler does not resolve each type of its signature. */
    data object Unstated : DeclarationOverload

    /** Text in the grammar of [DeclarationOverloadSyntax]. It is empty for a property without a receiver. */
    @ConsistentCopyVisibility data class Stated internal constructor(val text: String) : DeclarationOverload

    /**
     * The parameters of a compiled Java method in the grammar of [JavaParameterSyntax]. Kotlin reads another type for a
     * parameter when a new version of the library annotates it with `@NotNull`, but its erased Java type stays.
     */
    @ConsistentCopyVisibility data class JavaErased internal constructor(val text: String) : DeclarationOverload

    companion object {
        fun of(facts: DeclarationOverloadFacts): DeclarationOverload = DeclarationOverloadText.of(facts)

        /** The overload of a compiled Java method with these erased types, such as `java.lang.String[]`. */
        fun ofJava(erasedParameters: List<String>): DeclarationOverload {
            val text = erasedParameters.joinToString(separator = ",", prefix = "(", postfix = ")")
            return if (JavaParameterSyntax.admits(text)) JavaErased(text) else Unstated
        }

        /** Admits what [storedText] wrote for [kind]. Only the compiler can say that a declaration has it. */
        fun restore(
            kind: CompilerSymbolKind,
            stored: String?,
        ): Refinement<DeclarationOverload, DeclarationOverloadFailure> =
            when {
                stored == null -> Refinement.Refined(Unstated)
                stored.startsWith(JAVA_MARK) -> restoreJava(kind, stored.removePrefix(JAVA_MARK))
                kind.admitsOverload(stored) -> Refinement.Refined(Stated(stored))
                else -> Refinement.Rejected(DeclarationOverloadFailure.MALFORMED)
            }

        private fun restoreJava(
            kind: CompilerSymbolKind,
            text: String,
        ): Refinement<DeclarationOverload, DeclarationOverloadFailure> =
            if (kind == CompilerSymbolKind.FUNCTION && JavaParameterSyntax.admits(text))
                Refinement.Refined(JavaErased(text))
            else Refinement.Rejected(DeclarationOverloadFailure.MALFORMED)
    }
}

/** The form for a document that leaves out an overload that no compiler fact states. */
fun DeclarationOverload.storedText(): String? =
    when (this) {
        DeclarationOverload.Unstated -> null
        is DeclarationOverload.Stated -> text
        is DeclarationOverload.JavaErased -> JAVA_MARK + text
    }

private fun CompilerSymbolKind.admitsOverload(text: String): Boolean =
    when (this) {
        CompilerSymbolKind.CONSTRUCTOR,
        CompilerSymbolKind.FUNCTION -> DeclarationOverloadSyntax(text).isFunction()
        CompilerSymbolKind.PROPERTY -> DeclarationOverloadSyntax(text).isProperty()
        CompilerSymbolKind.CLASSLIKE,
        CompilerSymbolKind.ENUM_ENTRY,
        CompilerSymbolKind.TYPE_ALIAS -> false
    }
