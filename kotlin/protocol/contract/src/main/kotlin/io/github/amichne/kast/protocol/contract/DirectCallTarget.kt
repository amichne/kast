package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.DeclarationKey

/** Why Kast cannot prove that no source calls the declaration of a key. */
sealed interface DirectCallTargetFailure {
    data class InvalidKey(val reason: DeclarationKeyDocumentFailure) : DirectCallTargetFailure

    /** Source does not call a class, a property or a type alias. It calls a constructor or a function. */
    data object NotAFunction : DirectCallTargetFailure

    /** A library declares the function, and Kast proves only that nothing calls a function of the source. */
    data object InLibrary : DirectCallTargetFailure

    /** An enum constant without arguments calls the constructor, but the search for references does not find it. */
    data object Constructor : DirectCallTargetFailure

    /** A string template and `+` call `toString()`, but the search for references does not find them. */
    data object StringConversion : DirectCallTargetFailure

    /** A data class calls `equals` and `hashCode` of each property, but no source contains these calls. */
    data object Equality : DirectCallTargetFailure
}

/** The key of one source function whose every direct call in source is a reference that Kast finds. */
@JvmInline
value class DirectCallTarget private constructor(val key: DeclarationKeyDocument) {
    companion object {
        /** A Java override has the parameter type `kotlin.Any!`, or `kotlin.Any` with a nullability annotation. */
        private val equality = Regex("""\.(equals:\(kotlin\.Any[?!]?\)|hashCode:\(\))$""")

        fun parse(raw: String): Refinement<DirectCallTarget, DirectCallTargetFailure> =
            when (val key = DeclarationKey.parse(raw)) {
                is Refinement.Refined ->
                    when (val declaration = key.value) {
                        is DeclarationKey.Source -> admit(declaration)
                        is DeclarationKey.Library -> Refinement.Rejected(DirectCallTargetFailure.InLibrary)
                    }
                is Refinement.Rejected ->
                    Refinement.Rejected(DirectCallTargetFailure.InvalidKey(key.failure.document()))
            }

        private fun admit(key: DeclarationKey.Source): Refinement<DirectCallTarget, DirectCallTargetFailure> =
            when (key.kind) {
                CompilerSymbolKind.FUNCTION ->
                    when {
                        key.value.endsWith(".toString:()") ->
                            Refinement.Rejected(DirectCallTargetFailure.StringConversion)
                        equality.containsMatchIn(key.value) -> Refinement.Rejected(DirectCallTargetFailure.Equality)
                        else -> Refinement.Refined(DirectCallTarget(DeclarationKeyDocument.from(key)))
                    }
                CompilerSymbolKind.CONSTRUCTOR -> Refinement.Rejected(DirectCallTargetFailure.Constructor)
                CompilerSymbolKind.CLASSLIKE,
                CompilerSymbolKind.ENUM_ENTRY,
                CompilerSymbolKind.PROPERTY,
                CompilerSymbolKind.TYPE_ALIAS -> Refinement.Rejected(DirectCallTargetFailure.NotAFunction)
            }
    }
}
