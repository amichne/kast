package io.github.amichne.kast.symbol.contract

/**
 * Writes the facts in the grammar of [DeclarationOverloadSyntax]. A type without a name leaves the text incomplete, so
 * the overload stays [DeclarationOverload.Unstated].
 */
internal class DeclarationOverloadText private constructor() {
    private val text = StringBuilder()
    private var complete = true

    private fun overload(facts: DeclarationOverloadFacts): DeclarationOverload {
        list(facts.typeParameters, Brackets.TYPE_PARAMETERS, ::typeParameter)
        list(facts.contexts, Brackets.CONTEXTS, ::type)
        when (val receiver = facts.receiver) {
            DeclarationReceiver.Absent -> Unit
            is DeclarationReceiver.Present -> list(listOf(receiver.type), Brackets.RECEIVER, ::type)
        }
        when (val parameters = facts.parameters) {
            DeclarationParameters.None -> Unit
            is DeclarationParameters.Of -> separated(parameters.values, Brackets.PARAMETERS, ::parameter)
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

    private fun <Value> list(values: List<Value>, brackets: Brackets, write: (Value) -> Unit) {
        if (values.isNotEmpty()) separated(values, brackets, write)
    }

    private fun <Value> separated(values: List<Value>, brackets: Brackets, write: (Value) -> Unit) {
        text.append(brackets.open)
        values.forEachIndexed { index, value ->
            if (index > 0) text.append(brackets.separator)
            write(value)
        }
        text.append(brackets.close)
    }

    private fun typeParameter(parameter: DeclarationTypeParameter) {
        text.append(nameText(parameter.name))
        list(parameter.bounds, Brackets.BOUNDS, ::type)
    }

    private fun parameter(parameter: DeclarationParameter) {
        text.append(parameter.arity.prefix())
        type(parameter.type)
    }

    private fun type(type: DeclarationType) {
        when (type) {
            is DeclarationType.OfClass -> {
                // A class of the root package starts with a dot, because a type parameter can have the same name.
                if ('.' !in type.name.value) text.append('.')
                text.append(type.name.value)
                list(type.arguments, Brackets.TYPE_ARGUMENTS, ::argument)
                text.append(type.nullability.keyText())
            }
            is DeclarationType.OfTypeParameter -> text.append(nameText(type.name)).append(type.nullability.keyText())
            is DeclarationType.Between -> separated(listOf(type.lower, type.upper), Brackets.RANGE, ::type)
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

    private enum class Brackets(val open: String, val close: String, val separator: String = ",") {
        TYPE_PARAMETERS("<", ">"),
        TYPE_ARGUMENTS("<", ">"),
        CONTEXTS("context[", "]"),
        RECEIVER("[", "]"),
        PARAMETERS("(", ")"),
        BOUNDS(":", "", "&"),
        RANGE("(", ")", ".."),
    }

    companion object {
        fun of(facts: DeclarationOverloadFacts): DeclarationOverload = DeclarationOverloadText().overload(facts)
    }
}

private fun DeclarationNullability.keyText(): String =
    when (this) {
        DeclarationNullability.NOT_NULL -> ""
        DeclarationNullability.NULLABLE -> "?"
        DeclarationNullability.PLATFORM -> "!"
        DeclarationNullability.DEFINITELY_NOT_NULL -> DEFINITELY_NOT_NULL_MARK
    }
