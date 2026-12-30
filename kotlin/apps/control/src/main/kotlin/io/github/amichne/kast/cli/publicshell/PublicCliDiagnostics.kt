package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.DirectCallTargetFailure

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
        PublicCliInvocationFailure.RULE_FILE_REQUIRED ->
            "Name one rule file: kast rule check FILE or kast rule baseline FILE. " +
                "Use kast describe rule.check --section input for the schema of the file."
        PublicCliInvocationFailure.MIXED_INPUT_MODES ->
            "Use --request FILE or --request - without semantic flags or --verbose. A query file also takes --bind."
        PublicCliInvocationFailure.INVALID_SOURCE ->
            "Select one source: --name, --ref, --file with --offset, --all, --from or --impact-seed."
        PublicCliInvocationFailure.INVALID_SCHEMA_SELECTION ->
            "Use --section input or output with --pointer (empty for root), --cursor >= 0, " +
                "--max-results 1..128, and --max-returned-bytes 1024..65536. Pointers use JSON Pointer syntax. " +
                "An agent command prints its whole output schema and accepts none of these except --section output."
    }

internal fun publicCliInputDiagnostic(failure: PublicCliInputFailure): String =
    "kast: " +
        when (failure) {
            PublicInputReadFailure.IO ->
                "Request input read failed. Use --request FILE for a readable JSON file or --request - for JSON on stdin."
            PublicInputReadFailure.INVALID ->
                "Request input is invalid. Supply one UTF-8 JSON argument document with a request field."
            PublicInputReadFailure.TOO_LARGE -> "Request input exceeds the protocol size limit."
            is QueryFileFailure -> queryFileDiagnostic(failure)
            is RuleFileFailure -> ruleFileDiagnostic(failure)
            is RuleBaselineFailure -> ruleBaselineDiagnostic(failure)
            is InspectionProfileUnread ->
                when (failure.reason) {
                    PublicInputReadFailure.IO ->
                        "INSPECTION_PROFILE_UNREADABLE. Kast cannot read the profile. Check its path."
                    PublicInputReadFailure.INVALID ->
                        "MALFORMED_INSPECTION_PROFILE. A profile is one XML file in UTF-8."
                    PublicInputReadFailure.TOO_LARGE -> "The inspection profile exceeds the protocol size limit."
                }
            is RuleSarifFailure ->
                "$failure. --format sarif needs ${failure.option} in the workspace, because a viewer " +
                    "finds no file outside it."
        }

private fun ruleFileDiagnostic(failure: RuleFileFailure): String =
    when (failure) {
        is RuleFileFailure.Unread ->
            when (failure.reason) {
                PublicInputReadFailure.IO -> "RULE_FILE_UNREADABLE. Kast cannot read the rule file. Check its path."
                PublicInputReadFailure.INVALID -> "MALFORMED_RULE_FILE. A rule file is one JSON object in UTF-8."
                PublicInputReadFailure.TOO_LARGE -> "The rule file exceeds the protocol size limit."
            }
        RuleFileFailure.Malformed ->
            "MALFORMED_RULE_FILE. A rule file has the fields type, format, id and constraint, and no other field. " +
                "Use kast describe rule.check --section input for its schema."
        is RuleFileFailure.UnsupportedFormat ->
            "UNSUPPORTED_RULE_FORMAT. The file has format ${failure.format}, and this Kast reads format " +
                "$RULE_FILE_FORMAT."
        RuleFileFailure.InvalidId ->
            "INVALID_RULE_ID. An id starts with a lower-case letter and has at most 100 lower-case letters, " +
                "digits and hyphens."
        is RuleFileFailure.Target -> ruleTargetDiagnostic(failure.reason)
        RuleFileFailure.OtherFunction ->
            "RULE_FOR_OTHER_FUNCTION. The target of the rule is not the function in the field old of the recipe."
    }

private fun ruleBaselineDiagnostic(failure: RuleBaselineFailure): String =
    when (failure) {
        is RuleBaselineFailure.Unread ->
            when (failure.reason) {
                PublicInputReadFailure.IO -> "RULE_BASELINE_UNREADABLE. Kast cannot read the baseline. Check its path."
                PublicInputReadFailure.INVALID -> "MALFORMED_RULE_BASELINE. A baseline is one JSON object in UTF-8."
                PublicInputReadFailure.TOO_LARGE -> "The baseline exceeds the protocol size limit."
            }
        RuleBaselineFailure.Malformed ->
            "MALFORMED_RULE_BASELINE. A baseline has the fields type, format, rule, target and entries, and it can " +
                "have waivers. A waiver has the fields declaration_key, calls, owner, reason and expires. " +
                "Use kast rule baseline FILE to print a baseline."
        is RuleBaselineFailure.UnsupportedFormat ->
            "UNSUPPORTED_RULE_BASELINE_FORMAT. The baseline has format ${failure.format}, and this Kast reads format " +
                "$RULE_BASELINE_FORMAT."
        RuleBaselineFailure.OtherRule ->
            "RULE_BASELINE_FOR_OTHER_RULE. The rule of the baseline is not the id of the rule in FILE."
        RuleBaselineFailure.OtherTarget ->
            "RULE_BASELINE_FOR_OTHER_TARGET. The target of the baseline is not the function that the rule forbids."
        is RuleBaselineFailure.InvalidKey ->
            "INVALID_DECLARATION_KEY (${failure.reason}). Correct the declaration_key of ${failure.at.pointer}."
        is RuleBaselineFailure.InvalidCount ->
            "INVALID_CALL_COUNT. ${failure.at.pointer} needs calls of 1 or more. Remove an entry without a call."
        is RuleBaselineFailure.InvalidWaiver ->
            "INVALID_RULE_WAIVER (${failure.problem}). ${failure.at.pointer} " +
                when (failure.problem) {
                    RuleWaiverProblem.OWNER_BLANK -> "needs an owner who answers for the calls."
                    RuleWaiverProblem.REASON_BLANK -> "needs a reason."
                    RuleWaiverProblem.EXPIRES_NOT_A_DATE -> "needs expires as a date, such as 2027-03-31."
                }
        is RuleBaselineFailure.RepeatedKey ->
            "REPEATED_DECLARATION_KEY. ${failure.at.pointer} has the key of an earlier entry or waiver. Keep one."
    }

private fun ruleTargetDiagnostic(failure: DirectCallTargetFailure): String =
    when (failure) {
        is DirectCallTargetFailure.InvalidKey ->
            "INVALID_DECLARATION_KEY (${failure.reason}). Copy the key of the function from " +
                "kast query --name NAME --fields key."
        DirectCallTargetFailure.NotAFunction ->
            "RULE_TARGET_NOT_A_FUNCTION. NO_DIRECT_CALLS takes the key of a function."
        DirectCallTargetFailure.MappedType ->
            "RULE_TARGET_HAS_TWO_NAMES. Kotlin and Java use different names for the type of this function, as in " +
                "kotlin.collections.List and java.util.List, so the calls of one name do not prove that nothing calls it."
        DirectCallTargetFailure.Constructor ->
            "RULE_TARGET_IS_A_CONSTRUCTOR. Kast does not find the constructor call of an enum constant without " +
                "arguments, so it cannot prove that nothing calls a constructor."
        DirectCallTargetFailure.StringConversion ->
            "RULE_TARGET_CONVERTS_TO_STRING. Kast does not find the toString() call of a string template, " +
                "so it cannot prove that nothing calls toString()."
        DirectCallTargetFailure.Equality ->
            "RULE_TARGET_COMPARES_VALUES. A data class calls equals and hashCode of its properties, and no source " +
                "contains these calls, so Kast cannot prove that nothing calls them."
    }

private fun queryFileDiagnostic(failure: QueryFileFailure): String =
    when (failure) {
        QueryFileFailure.Malformed ->
            "MALFORMED_QUERY_FILE. A query file has the fields type, parameters and request, and no other field. " +
                "Declare a parameter as \"NAME\": {\"type\": \"TYPE\"}, where TYPE is one of: " +
                "${QueryParameterType.entries.joinToString(", ")}."
        QueryFileFailure.BindingWithoutFile ->
            "BINDING_WITHOUT_QUERY_FILE. --bind gives a value to a parameter of a query file. " +
                "Give the document the type QUERY_FILE, or remove --bind."
        QueryFileFailure.RunRequired -> "QUERY_FILE_RUN_REQUIRED. The request of a query file has the type RUN."
        QueryFileFailure.IssuedReference ->
            "QUERY_FILE_HOLDS_ISSUED_REFERENCE. A ref, a retained result and an impact seed expire, " +
                "so a query file cannot hold one. " +
                "Start from DECLARATION_KEY for a declaration, and use QUERY as the right input of a step."
        QueryFileFailure.FileOffset ->
            "QUERY_FILE_HOLDS_FILE_OFFSET. An edit moves another declaration to the offset of AT_LOCATION, " +
                "so a query file cannot hold one. Start from DECLARATION_KEY."
        is QueryFileFailure.Parameter ->
            "PARAMETER_${failure.problem}. " + parameterDiagnostic(failure.name.value, failure.problem)
    }

private fun parameterDiagnostic(name: String, problem: QueryParameterProblem): String =
    when (problem) {
        QueryParameterProblem.UNDECLARED -> "The request uses $name. Declare it in the parameters of the file."
        QueryParameterProblem.UNUSED -> "The request does not use $name. Use it, or remove its declaration."
        QueryParameterProblem.UNBOUND -> "$name has no value. Pass --bind $name=VALUE."
        QueryParameterProblem.UNKNOWN -> "The query file declares no parameter $name."
        QueryParameterProblem.WRONG_FIELD ->
            "The request uses $name in a field that does not take its type. " +
                QueryParameterType.entries.joinToString("; ") { "$it: ${it.fields.joinToString(", ")}" } +
                "."
    }
