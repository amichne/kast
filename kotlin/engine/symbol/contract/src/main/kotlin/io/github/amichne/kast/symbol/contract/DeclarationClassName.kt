package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

enum class DeclarationClassNameFailure {
    BLANK,
    TOO_LONG,
    INVALID_SEGMENT,
}

/**
 * The qualified name of one class as Kotlin source writes it, such as `kotlin.collections.Map.Entry`. A part that is no
 * plain identifier has backticks.
 */
@JvmInline
value class DeclarationClassName private constructor(val value: String) : Comparable<DeclarationClassName> {
    override fun compareTo(other: DeclarationClassName): Int = value.compareTo(other.value)

    companion object {
        private const val MAX_LENGTH = 512

        /** The compiler separates packages with `/`; source separates them with `.`. Both name the same class. */
        fun parse(raw: String): Refinement<DeclarationClassName, DeclarationClassNameFailure> {
            val name = raw.replace('/', '.')
            return when {
                name.isBlank() -> Refinement.Rejected(DeclarationClassNameFailure.BLANK)
                name.length > MAX_LENGTH -> Refinement.Rejected(DeclarationClassNameFailure.TOO_LONG)
                !name.split('.').all(::isNameSegment) ->
                    Refinement.Rejected(DeclarationClassNameFailure.INVALID_SEGMENT)
                else -> Refinement.Refined(DeclarationClassName(name))
            }
        }

        /** The compiler gives each class that it resolved a name here, also one that source writes in backticks. */
        fun fromCompiler(raw: String): Refinement<DeclarationClassName, DeclarationClassNameFailure> {
            val segments = raw.split('/', '.')
            return when {
                raw.isBlank() -> Refinement.Rejected(DeclarationClassNameFailure.BLANK)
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
internal fun nameText(name: String): String = if (isNameSegment(name)) name else "`$name`"

/** A name segment holds every character that Kotlin and Java permit in an unquoted name. */
internal fun isNameSegment(segment: String): Boolean =
    segment.isNotEmpty() && segment[0].isNameStart() && segment.all(Char::isNamePart)

internal fun Char.isNameStart(): Boolean = Character.isJavaIdentifierStart(this)

internal fun Char.isNamePart(): Boolean = Character.isJavaIdentifierPart(this) && !Character.isIdentifierIgnorable(this)
