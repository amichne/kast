package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

internal fun describeCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> =
    when (arguments.words.size) {
        1 -> describePublic(arguments, null)
        2 -> describeNamed(arguments, arguments.words[1])
        else -> Refinement.Rejected(PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND)
    }

private fun describeNamed(
    arguments: LexicalArguments,
    name: String,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val public = PublicCliCommandId.entries.singleOrNull { it.id == name }
    val agent = PublicAgentCommand.parse(name)
    return when {
        public != null -> describePublic(arguments, public)
        agent != null -> describeAgent(arguments, agent)
        else -> Refinement.Rejected(PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND)
    }
}

private fun describePublic(
    arguments: LexicalArguments,
    selected: PublicCliCommandId?,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val section =
        when (arguments[PublicCliFlag.SECTION]) {
            null -> if (selected == null) PublicCliDescribeSection.INVENTORY else PublicCliDescribeSection.SUMMARY
            "input" -> PublicCliDescribeSection.INPUT
            "output" -> PublicCliDescribeSection.OUTPUT
            "examples" -> PublicCliDescribeSection.EXAMPLES
            else -> return PublicCliFlag.SECTION.invalidValue()
        }
    if (selected == null && section != PublicCliDescribeSection.INVENTORY)
        return Refinement.Rejected(PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND)
    return describeSelection(arguments, selected, section)
}

/** An agent command has one section, its output schema, which `--section output` may name. */
private fun describeAgent(
    arguments: LexicalArguments,
    command: PublicAgentCommand,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val browseFlags =
        setOf(PublicCliFlag.POINTER, PublicCliFlag.CURSOR, PublicCliFlag.MAX_RESULTS, PublicCliFlag.MAX_BYTES)
    if (arguments.options.keys.any { it in browseFlags })
        return Refinement.Rejected(PublicCliInvocationFailure.INVALID_SCHEMA_SELECTION)
    return when (arguments[PublicCliFlag.SECTION]) {
        null,
        "output" -> Refinement.Refined(PublicCliCommand.DescribeAgent(command))
        else -> PublicCliFlag.SECTION.invalidValue()
    }
}

private fun describeSelection(
    arguments: LexicalArguments,
    selected: PublicCliCommandId?,
    section: PublicCliDescribeSection,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val browseFlags =
        setOf(PublicCliFlag.POINTER, PublicCliFlag.CURSOR, PublicCliFlag.MAX_RESULTS, PublicCliFlag.MAX_BYTES)
    if (arguments.options.keys.none { it in browseFlags })
        return Refinement.Refined(PublicCliCommand.Describe(selected, section))
    if (
        section !in setOf(PublicCliDescribeSection.INPUT, PublicCliDescribeSection.OUTPUT) ||
            !arguments.has(PublicCliFlag.POINTER)
    )
        return Refinement.Rejected(PublicCliInvocationFailure.INVALID_SCHEMA_SELECTION)
    return when (
        val selection =
            PublicSchemaSelection.parse(
                pointer = requireNotNull(arguments[PublicCliFlag.POINTER]),
                cursor = arguments[PublicCliFlag.CURSOR] ?: "0",
                maxEntries = arguments[PublicCliFlag.MAX_RESULTS] ?: "16",
                maxBytes = arguments[PublicCliFlag.MAX_BYTES] ?: "16384",
            )
    ) {
        is Refinement.Rejected -> selection
        is Refinement.Refined -> Refinement.Refined(PublicCliCommand.Describe(selected, section, selection.value))
    }
}
