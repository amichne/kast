package io.github.amichne.kast.symbol.contract

/**
 * A modifier of a declaration. `OPEN`, `ABSTRACT` and `SEALED` name the keyword that the source writes, so a compiler
 * plugin never adds them; [DeclarationModality] is the result after plugins. The compiler decides each other modifier.
 */
enum class DeclarationModifier {
    ABSTRACT,
    ACTUAL,
    CONST,
    DATA,
    EXPECT,
    EXTERNAL,
    INFIX,
    INLINE,
    OPEN,
    OPERATOR,
    OVERRIDE,
    SEALED,
    SUSPEND,
    VALUE,
}

enum class DeclarationModality {
    ABSTRACT,
    FINAL,
    OPEN,
    SEALED,
}

/** The modality after the compiler plugins of the module, or the reason that the read cannot state it. */
sealed interface DeclarationModalityFact {
    data class Effective(val modality: DeclarationModality) : DeclarationModalityFact

    /** The build gives the compiler a plugin that this read does not apply, and a plugin can open a declaration. */
    data object PluginNotApplied : DeclarationModalityFact
}

/** Whether the compiler resolved every annotation that the declaration carries. */
enum class DeclarationAnnotationResolution {
    COMPLETE,
    INCOMPLETE,
}

/** Annotation class names, sorted and distinct. An annotation written through an alias gives the name of its class. */
class DeclarationAnnotations
private constructor(
    val names: List<DeclarationClassName>,
    val resolution: DeclarationAnnotationResolution,
) {
    override fun equals(other: Any?): Boolean =
        other is DeclarationAnnotations && names == other.names && resolution == other.resolution

    override fun hashCode(): Int = 31 * names.hashCode() + resolution.hashCode()

    override fun toString(): String = "DeclarationAnnotations(${names.map { it.value }}, $resolution)"

    companion object {
        fun of(names: Set<DeclarationClassName>, resolution: DeclarationAnnotationResolution): DeclarationAnnotations =
            DeclarationAnnotations(names.sorted(), resolution)
    }
}

enum class DeclarationParameterArity {
    SINGLE,
    VARARG,
}

internal fun DeclarationParameterArity.prefix(): String =
    when (this) {
        DeclarationParameterArity.SINGLE -> ""
        DeclarationParameterArity.VARARG -> "vararg "
    }

/** A vararg parameter has the type of one element. */
data class DeclarationParameter(val type: DeclarationType, val arity: DeclarationParameterArity) {
    fun render(): String = arity.prefix() + type.render()
}

/** A type parameter with its bounds. The bound `Any?` says nothing, so [of] omits it. */
data class DeclarationTypeParameter private constructor(val name: String, val bounds: List<DeclarationType>) {
    /** The bounds in Kotlin notation. A second bound repeats the name. */
    fun render(): String = if (bounds.isEmpty()) name else bounds.joinToString(", ") { "$name : ${it.render()}" }

    companion object {
        fun of(name: String, bounds: List<DeclarationType>): DeclarationTypeParameter =
            DeclarationTypeParameter(name, bounds.filterNot { it.isNoBound() })
    }
}

private fun DeclarationType.isNoBound(): Boolean =
    when (this) {
        is DeclarationType.OfClass ->
            name.value == ANY &&
                (nullability == DeclarationNullability.NULLABLE || nullability == DeclarationNullability.PLATFORM)
        is DeclarationType.OfTypeParameter,
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> false
    }

sealed interface DeclarationReceiver {
    data object Absent : DeclarationReceiver

    data class Present(val type: DeclarationType) : DeclarationReceiver
}

sealed interface DeclarationTypes {
    /** A class, an enum entry or a type alias takes no parameters and returns nothing. */
    data object NotCallable : DeclarationTypes

    data class Variable(
        val context: List<DeclarationType>,
        val receiver: DeclarationReceiver,
        val type: DeclarationType,
    ) : DeclarationTypes

    /**
     * [typeParameters] are those of the function and each other one that a parameter uses, such as one of its class.
     */
    data class Function(
        val context: List<DeclarationType>,
        val typeParameters: List<DeclarationTypeParameter>,
        val receiver: DeclarationReceiver,
        val parameters: List<DeclarationParameter>,
        val result: DeclarationType,
    ) : DeclarationTypes {
        /** The text from which [DeclarationParameterListPattern] reads this list again, unless a type is unresolved. */
        fun renderParameters(): String {
            val declared =
                if (typeParameters.isEmpty()) "" else typeParameters.joinToString(", ", "<", ">") { it.render() }
            return parameters.joinToString(", ", "$declared(", ")") { it.render() }
        }
    }
}

/** Compiler facts of one exact declaration that a rule can select on. */
data class DeclarationFacts(
    val annotations: DeclarationAnnotations,
    val modifiers: Set<DeclarationModifier>,
    val modality: DeclarationModalityFact,
    val types: DeclarationTypes,
)
