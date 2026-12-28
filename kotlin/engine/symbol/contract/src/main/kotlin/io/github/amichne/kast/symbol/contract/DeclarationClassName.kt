package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

enum class DeclarationClassNameFailure {
    BLANK,
    TOO_LONG,
    INVALID_SEGMENT,
}

/** The qualified name of one class as Kotlin source writes it, such as `kotlin.collections.Map.Entry`. */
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
    }
}

/** A name segment holds every character that Kotlin and Java permit in an unquoted name. */
internal fun isNameSegment(segment: String): Boolean =
    segment.isNotEmpty() && segment[0].isNameStart() && segment.all(Char::isNamePart)

internal fun Char.isNameStart(): Boolean = Character.isJavaIdentifierStart(this)

internal fun Char.isNamePart(): Boolean = Character.isJavaIdentifierPart(this) && !Character.isIdentifierIgnorable(this)
