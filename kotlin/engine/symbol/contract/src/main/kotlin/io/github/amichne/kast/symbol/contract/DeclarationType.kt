package io.github.amichne.kast.symbol.contract

/** What one use of a type says about null. */
enum class DeclarationNullability {
    NOT_NULL,
    NULLABLE,

    /** Java declares the type and states nothing about null. */
    PLATFORM,

    /** `T & Any`: a type parameter that the declaration narrows to its values that are not null. */
    DEFINITELY_NOT_NULL,
}

enum class DeclarationVariance {
    INVARIANT,
    IN,
    OUT,
}

sealed interface DeclarationTypeArgument {
    data object Star : DeclarationTypeArgument

    data class Projected(val variance: DeclarationVariance, val type: DeclarationType) : DeclarationTypeArgument
}

/**
 * The type that the compiler gives to one part of a declaration, detached from its analysis session. Each alias is
 * expanded. A function type is its class, so `(A) -> B` is `kotlin.Function1<A, B>`.
 */
sealed interface DeclarationType {
    data class OfClass(
        val name: DeclarationClassName,
        val arguments: List<DeclarationTypeArgument>,
        val nullability: DeclarationNullability,
    ) : DeclarationType

    data class OfTypeParameter(val name: String, val nullability: DeclarationNullability) : DeclarationType

    /** A Java type that Kotlin reads as a range, such as a list that can be read-only or mutable. */
    data class Between(val lower: DeclarationType, val upper: DeclarationType) : DeclarationType

    data object Dynamic : DeclarationType

    /** The type has no name that source elsewhere can write, such as a local class or an anonymous object. */
    data object Unnamed : DeclarationType

    /** The compiler resolves no type here, so no statement about this part has a proof. */
    data object Unresolved : DeclarationType
}

/**
 * Text of the type in the notation of [DeclarationTypePattern], except for an unnamed or unresolved part, or a class
 * name in backticks. A range gives its wider type with `!`, which selects the range again.
 */
fun DeclarationType.render(): String =
    when (this) {
        is DeclarationType.OfClass -> {
            val list = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { it.render() }
            "${name.value}$list${nullability.suffix()}"
        }
        is DeclarationType.OfTypeParameter -> "$name${nullability.suffix()}"
        is DeclarationType.Between -> upper.asPlatform().render()
        DeclarationType.Dynamic -> "dynamic"
        DeclarationType.Unnamed -> "<unnamed>"
        DeclarationType.Unresolved -> "<unresolved>"
    }

/** Whether the compiler resolved each part of the type. */
fun DeclarationType.isResolved(): Boolean =
    when (this) {
        is DeclarationType.OfClass ->
            arguments.all { argument ->
                when (argument) {
                    DeclarationTypeArgument.Star -> true
                    is DeclarationTypeArgument.Projected -> argument.type.isResolved()
                }
            }
        is DeclarationType.Between -> lower.isResolved() && upper.isResolved()
        is DeclarationType.OfTypeParameter,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed -> true
        DeclarationType.Unresolved -> false
    }

internal fun DeclarationNullability.suffix(): String =
    when (this) {
        DeclarationNullability.NOT_NULL -> ""
        DeclarationNullability.NULLABLE -> "?"
        DeclarationNullability.PLATFORM -> "!"
        DeclarationNullability.DEFINITELY_NOT_NULL -> " & Any"
    }

internal const val ANY = "kotlin.Any"

/** The classes that also name a primitive type of Java. */
internal val JAVA_PRIMITIVES: Set<String> =
    setOf("Boolean", "Byte", "Char", "Double", "Float", "Int", "Long", "Short").mapTo(mutableSetOf()) { "kotlin.$it" }

/**
 * The type of a Java parameter that is an object. Java declares `int` and `@NotNull Integer` as two overloads, and the
 * compiler gives `kotlin.Int` for both, so the object keeps the mark of Java.
 */
fun DeclarationType.asJavaObject(): DeclarationType =
    when (this) {
        is DeclarationType.OfClass ->
            if (nullability == DeclarationNullability.NOT_NULL && name.value in JAVA_PRIMITIVES)
                copy(nullability = DeclarationNullability.PLATFORM)
            else this
        is DeclarationType.OfTypeParameter,
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> this
    }

private fun DeclarationTypeArgument.render(): String =
    when (this) {
        DeclarationTypeArgument.Star -> "*"
        is DeclarationTypeArgument.Projected ->
            when (variance) {
                DeclarationVariance.INVARIANT -> type.render()
                DeclarationVariance.IN -> "in ${type.render()}"
                DeclarationVariance.OUT -> "out ${type.render()}"
            }
    }
