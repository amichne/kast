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

/** Annotation class names, sorted and distinct. An annotation written through an alias gives both names. */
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

/** The text that selects this exact list again, unless a type is unresolved or is a range of Java types. */
fun List<DeclarationParameter>.renderList(): String = joinToString(", ", "(", ")") { it.render() }

/** A vararg parameter has the type of one element. */
data class DeclarationParameter(val type: DeclarationType, val arity: DeclarationParameterArity) {
    fun render(): String = arity.prefix() + type.render()
}

sealed interface DeclarationReceiver {
    data object Absent : DeclarationReceiver

    data class Present(val type: DeclarationType) : DeclarationReceiver
}

sealed interface DeclarationTypes {
    /** A class, an enum entry or a type alias takes no parameters and returns nothing. */
    data object NotCallable : DeclarationTypes

    data class Variable(val receiver: DeclarationReceiver, val type: DeclarationType) : DeclarationTypes

    data class Function(
        val receiver: DeclarationReceiver,
        val parameters: List<DeclarationParameter>,
        val result: DeclarationType,
    ) : DeclarationTypes
}

/** Compiler facts of one exact declaration that a rule can select on. */
data class DeclarationFacts(
    val annotations: DeclarationAnnotations,
    val modifiers: Set<DeclarationModifier>,
    val modality: DeclarationModalityFact,
    val types: DeclarationTypes,
)
