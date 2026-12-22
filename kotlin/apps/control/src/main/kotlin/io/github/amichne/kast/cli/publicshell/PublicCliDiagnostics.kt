package io.github.amichne.kast.cli.publicshell

/**
 * Names the problem, the flag that has it and the accepted values. Bounded guidance never repeats request payloads,
 * paths, or enterprise identifiers.
 */
internal fun publicCliArgumentDiagnostic(failure: PublicCliArgumentFailure): String =
    "kast: ${failure.token}. " +
        when (failure) {
            is PublicCliArgumentFailure.Flag -> flagDiagnostic(failure.flag, failure.problem)
            is PublicCliArgumentFailure.Conflict ->
                "${failure.flag.spelling} does not apply to these flags. ${failure.combination.guidance}"
            is PublicCliArgumentFailure.UnknownOption ->
                when (val option = failure.option) {
                    is PublicCliOptionSpelling.Printable -> "No kast command has the flag ${option.text}. "
                    PublicCliOptionSpelling.Withheld -> "The command line has an argument that is not a flag. "
                } + "Add --help to the command to list its flags."
            is PublicCliInvocationFailure -> invocationDiagnostic(failure)
        }

private fun flagDiagnostic(flag: PublicCliFlag, problem: PublicCliFlagProblem): String =
    when (problem) {
        PublicCliFlagProblem.MISSING_VALUE -> "${flag.spelling} is missing or has no value. Pass ${flag.usage()}."
        PublicCliFlagProblem.DUPLICATE_OPTION -> "${flag.spelling} is given more than once. Pass it once."
        PublicCliFlagProblem.INVALID_VALUE ->
            when (val values = flag.values()) {
                PublicCliFlagValues.None -> "${flag.spelling} takes no value."
                is PublicCliFlagValues.OneOf ->
                    "${flag.spelling} does not accept this value. Accepted: ${values.spellings.joinToString(", ")}."
                is PublicCliFlagValues.ListOf ->
                    "${flag.spelling} does not accept this list. Accepted, each once and separated by commas: " +
                        "${values.spellings.joinToString(",")}."
                is PublicCliFlagValues.Open ->
                    "${flag.spelling} does not accept this value. Pass ${flag.usage()}" +
                        if (values.name == "N") ", where N is a whole number." else "."
            }
        PublicCliFlagProblem.IRRELEVANT_OPTION ->
            "This command does not accept ${flag.spelling}. Add --help to the command to list its flags."
    }

private fun invocationDiagnostic(failure: PublicCliInvocationFailure): String =
    when (failure) {
        PublicCliInvocationFailure.INVALID_COMMAND ->
            "These words are not a command. Use one of: " +
                PublicCliCommandId.entries.joinToString(", ") { "kast ${it.argv.joinToString(" ")}" } +
                ". Use kast --help for the agent and management commands."
        PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND ->
            "Name one command after kast describe: " +
                (PublicAgentCommand.entries.map { it.id } + PublicCliCommandId.entries.map { it.id }).joinToString(
                    ", "
                ) +
                "."
        PublicCliInvocationFailure.INVALID_JQ_OPTIONS ->
            "Supply --jq FILTER (1..32768 UTF-8 bytes) without --help. " +
                "Kast bundles jq support; " +
                "--jq-timeout-ms accepts 1..60000 (default 5000); --jq-max-bytes accepts 1..67108864 " +
                "(default 16777216). Companion options require --jq."
        PublicCliInvocationFailure.MIXED_INPUT_MODES ->
            "Use --request FILE or --request - without semantic flags or --verbose."
        PublicCliInvocationFailure.INVALID_SOURCE ->
            "Select one source: --name, --ref, --file with --offset, --all, --from or --impact-seed."
        PublicCliInvocationFailure.INVALID_SCHEMA_SELECTION ->
            "Use --section input or output with --pointer (empty for root), --cursor >= 0, " +
                "--max-results 1..128, and --max-returned-bytes 1024..65536. Pointers use JSON Pointer syntax. " +
                "An agent command prints its whole output schema and accepts none of these except --section output."
    }

internal fun publicCliInputDiagnostic(failure: PublicInputReadFailure): String =
    "kast: " +
        when (failure) {
            PublicInputReadFailure.IO ->
                "Request input read failed. Use --request FILE for a readable JSON file or --request - for JSON on stdin."
            PublicInputReadFailure.INVALID ->
                "Request input is invalid. Supply one UTF-8 JSON argument document with a request field."
            PublicInputReadFailure.TOO_LARGE -> "Request input exceeds the protocol size limit."
        }
