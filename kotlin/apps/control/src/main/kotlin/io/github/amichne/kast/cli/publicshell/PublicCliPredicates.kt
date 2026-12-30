package io.github.amichne.kast.cli.publicshell

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The predicate of one WHERE stage, as the public input schema writes it. */
@Serializable
internal sealed interface CliPredicate {
    @Serializable @SerialName("VISIBILITY") data class Visibility(val values: List<CliVisibility>) : CliPredicate

    @Serializable
    @SerialName("ANNOTATION")
    data class Annotation(@SerialName("class_name") val className: String) : CliPredicate

    @Serializable @SerialName("MODIFIER") data class Modifier(val values: List<CliModifier>) : CliPredicate

    @Serializable @SerialName("MODALITY") data class Modality(val values: List<CliModality>) : CliPredicate

    @Serializable
    @SerialName("DECLARED_TYPE")
    data class DeclaredType(val position: CliTypePosition, @SerialName("class_name") val className: String) :
        CliPredicate

    @Serializable @SerialName("PARAMETERS") data class Parameters(val list: String) : CliPredicate

    @Serializable @SerialName("NONE") data class None(val fact: CliAbsentFact) : CliPredicate

    @Serializable
    @SerialName("NOT_CALLED_IN")
    data class NotCalledIn(@SerialName("expansion_scope") val expansionScope: CliSourceDomain) : CliPredicate
}

@Serializable
internal enum class CliAbsentFact(val spelling: String) {
    ANNOTATION("annotation"),
    MODIFIER("modifier"),
    RECEIVER("receiver"),
    CONTEXT_PARAMETER("context-parameter"),
}

@Serializable
internal enum class CliTypePosition {
    RECEIVER,
    PARAMETER,
    RETURN,
}

@Serializable
internal enum class CliVisibility(val spelling: String) {
    PUBLIC("public"),
    PROTECTED("protected"),
    INTERNAL("internal"),
    PRIVATE("private"),
    LOCAL("local"),
}

@Serializable
internal enum class CliModifier(val spelling: String) {
    ABSTRACT("abstract"),
    ACTUAL("actual"),
    CONST("const"),
    DATA("data"),
    EXPECT("expect"),
    EXTERNAL("external"),
    INFIX("infix"),
    INLINE("inline"),
    OPEN("open"),
    OPERATOR("operator"),
    OVERRIDE("override"),
    SEALED("sealed"),
    SUSPEND("suspend"),
    VALUE("value"),
}

@Serializable
internal enum class CliModality(val spelling: String) {
    ABSTRACT("abstract"),
    FINAL("final"),
    OPEN("open"),
    SEALED("sealed"),
}

/** One comma-separated list lowers to one WHERE stage; duplicate and unknown spellings reject here. */
internal inline fun <reified Value : Enum<Value>> spelledValues(
    raw: String,
    spelling: (Value) -> String,
): List<Value>? {
    val names = raw.split(',')
    val values = names.mapNotNull { name -> enumValues<Value>().singleOrNull { spelling(it) == name } }
    return values.takeIf { it.size == names.size && it.distinct().size == it.size }
}

internal fun <Value> List<Value>.where(predicate: (List<Value>) -> CliPredicate): CliWhere = CliWhere(predicate(this))
