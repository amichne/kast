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

enum class DeclarationParameterArity {
    SINGLE,
    VARARG,
}

/** One value parameter. The type of a `vararg` parameter is the type of one element. */
data class DeclarationParameter(val type: DeclarationType, val arity: DeclarationParameterArity)

sealed interface DeclarationReceiver {
    data object Absent : DeclarationReceiver

    data class Present(val type: DeclarationType) : DeclarationReceiver
}

/** One type parameter with the bounds that the compiler gives it. */
data class DeclarationTypeParameter(val name: String, val bounds: List<DeclarationType>)
