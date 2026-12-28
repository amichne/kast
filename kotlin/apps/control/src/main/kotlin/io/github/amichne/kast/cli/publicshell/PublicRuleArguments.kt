package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

internal fun ruleCheckCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val file =
        when (val named = ruleFile(PublicCliCommandId.RULE_CHECK, arguments)) {
            is Refinement.Rejected -> return named
            is Refinement.Refined -> named.value
        }
    val baseline =
        when (val path = arguments[PublicCliFlag.BASELINE]) {
            null -> PublicCliBaseline.None
            "" -> return PublicCliFlag.BASELINE.invalidValue()
            else -> PublicCliBaseline.File(path)
        }
    val format =
        when (val spelling = arguments[PublicCliFlag.FORMAT]) {
            null -> RuleReportFormat.JSON
            else ->
                RuleReportFormat.entries.singleOrNull { it.spelling == spelling }
                    ?: return PublicCliFlag.FORMAT.invalidValue()
        }
    return Refinement.Refined(
        PublicCliCommand.RuleCheck(
            workspace = selectedWorkspace(arguments),
            file = file,
            baseline = baseline,
            format = format,
        )
    )
}

internal fun ruleBaselineCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> =
    when (val named = ruleFile(PublicCliCommandId.RULE_BASELINE, arguments)) {
        is Refinement.Rejected -> named
        is Refinement.Refined ->
            Refinement.Refined(PublicCliCommand.RuleBaseline(selectedWorkspace(arguments), named.value))
    }

/** The rule commands are the only ones that take a file as a word: `kast rule check FILE`. */
private fun ruleFile(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
): Refinement<String, PublicCliArgumentFailure> {
    val file = arguments.words.drop(command.argv.size).singleOrNull()
    return if (file.isNullOrEmpty()) Refinement.Rejected(PublicCliInvocationFailure.RULE_FILE_REQUIRED)
    else Refinement.Refined(file)
}
