package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

enum class DeclarationClassNameFailure {
    TOO_LONG,
    INVALID_SEGMENT,
}

/**
 * The qualified name of one class as Kotlin source writes it, such as `kotlin.collections.Map.Entry`. A part that is no
 * plain identifier has backticks.
 */
@JvmInline
value class DeclarationClassName private constructor(val value: String) {
    companion object {
        private const val MAX_LENGTH = 512

        /** The compiler separates packages with `/` and nested classes with `.`. */
        fun fromCompiler(raw: String): Refinement<DeclarationClassName, DeclarationClassNameFailure> {
            val segments = raw.split('/', '.')
            return when {
                raw.length > MAX_LENGTH -> Refinement.Rejected(DeclarationClassNameFailure.TOO_LONG)
                !segments.all(::isDeclarationName) -> Refinement.Rejected(DeclarationClassNameFailure.INVALID_SEGMENT)
                else -> Refinement.Refined(DeclarationClassName(segments.joinToString(".", transform = ::nameText)))
            }
        }
    }
}

/** Characters that no Kotlin or Java name on the JVM contains, so they can delimit names and types. */
private const val NAME_DELIMITERS = ".:;[]<>/\\`"

/** Whether the JVM permits [name] for a declaration, with or without backticks in source. */
internal fun isDeclarationName(name: String): Boolean =
    name.isNotBlank() && name.none { it in NAME_DELIMITERS || it.isISOControl() }

/** [name] as source writes it. */
internal fun nameText(name: String): String = if (isPlainName(name)) name else "`$name`"

internal fun isPlainName(name: String): Boolean =
    name.isNotEmpty() && isPlainNameStart(name[0]) && name.all(::isPlainNamePart)

internal fun isPlainNameStart(character: Char): Boolean = Character.isJavaIdentifierStart(character)

internal fun isPlainNamePart(character: Char): Boolean =
    Character.isJavaIdentifierPart(character) && !Character.isIdentifierIgnorable(character)
