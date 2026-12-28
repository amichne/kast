package io.github.amichne.kast.symbol.contract

private const val ANY = "kotlin.Any"

/**
 * Writes the facts in the grammar of [DeclarationOverloadSyntax]. A type without a name leaves the text incomplete, so
 * the overload stays [DeclarationOverload.Unstated].
 */
internal class DeclarationOverloadText private constructor() {
    private val text = StringBuilder()
    private var complete = true

    private fun overload(facts: DeclarationOverloadFacts): DeclarationOverload {
        list(facts.typeParameters, "<", ">", ::typeParameter)
        list(facts.contexts, "context[", "]", ::type)
        when (val receiver = facts.receiver) {
            DeclarationReceiver.Absent -> Unit
            is DeclarationReceiver.Present -> list(listOf(receiver.type), "[", "]", ::type)
        }
        when (val parameters = facts.parameters) {
            DeclarationParameters.None -> Unit
            is DeclarationParameters.Of -> separated(parameters.values, "(", ")", ::parameter)
        }
        when (val callers = facts.callers) {
            DeclarationVisibilityToCallers.Callable -> Unit
            is DeclarationVisibilityToCallers.Hidden -> {
                text.append(':')
                type(callers.type)
            }
        }
        return if (complete) DeclarationOverload.Stated(text.toString()) else DeclarationOverload.Unstated
    }

    private fun <Value> list(values: List<Value>, open: String, close: String, write: (Value) -> Unit) {
        if (values.isNotEmpty()) separated(values, open, close, write)
    }

    private fun <Value> separated(
        values: List<Value>,
        open: String,
        close: String,
        write: (Value) -> Unit,
        separator: String = ",",
    ) {
        text.append(open)
        values.forEachIndexed { index, value ->
            if (index > 0) text.append(separator)
            write(value)
        }
        text.append(close)
    }

    /** A parameter without a bound and one that states `Any?` are the same to the compiler. */
    private fun typeParameter(parameter: DeclarationTypeParameter) {
        text.append(nameText(parameter.name))
        val bounds = parameter.bounds.filterNot(DeclarationType::isUnbounded)
        if (bounds.isNotEmpty()) separated(bounds, open = ":", close = "", write = ::type, separator = "&")
    }

    private fun parameter(parameter: DeclarationParameter) {
        when (parameter.arity) {
            DeclarationParameterArity.SINGLE -> Unit
            DeclarationParameterArity.VARARG -> text.append("vararg ")
        }
        type(parameter.type)
    }

    private fun type(type: DeclarationType) {
        when (type) {
            is DeclarationType.OfClass -> {
                // A class of the root package starts with a dot, because a type parameter can have the same name.
                if ('.' !in type.name.value) text.append('.')
                text.append(type.name.value)
                list(type.arguments, "<", ">", ::argument)
                text.append(type.nullability.keyText())
            }
            is DeclarationType.OfTypeParameter -> text.append(nameText(type.name)).append(type.nullability.keyText())
            is DeclarationType.Between ->
                separated(listOf(type.lower, type.upper), open = "(", close = ")", write = ::type, separator = "..")
            DeclarationType.Dynamic,
            DeclarationType.Unnamed,
            DeclarationType.Unresolved -> complete = false
        }
    }

    private fun argument(argument: DeclarationTypeArgument) {
        when (argument) {
            DeclarationTypeArgument.Star -> text.append('*')
            is DeclarationTypeArgument.Projected -> {
                when (argument.variance) {
                    DeclarationVariance.INVARIANT -> Unit
                    DeclarationVariance.IN -> text.append("in ")
                    DeclarationVariance.OUT -> text.append("out ")
                }
                type(argument.type)
            }
        }
    }

    companion object {
        fun of(facts: DeclarationOverloadFacts): DeclarationOverload = DeclarationOverloadText().overload(facts)
    }
}

private fun DeclarationType.isUnbounded(): Boolean =
    when (this) {
        is DeclarationType.OfClass ->
            name.value == ANY &&
                when (nullability) {
                    DeclarationNullability.NULLABLE,
                    DeclarationNullability.PLATFORM -> true
                    DeclarationNullability.NOT_NULL,
                    DeclarationNullability.DEFINITELY_NOT_NULL -> false
                }
        is DeclarationType.OfTypeParameter,
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> false
    }

private fun DeclarationNullability.keyText(): String =
    when (this) {
        DeclarationNullability.NOT_NULL -> ""
        DeclarationNullability.NULLABLE -> "?"
        DeclarationNullability.PLATFORM -> "!"
        DeclarationNullability.DEFINITELY_NOT_NULL -> DEFINITELY_NOT_NULL_MARK
    }
