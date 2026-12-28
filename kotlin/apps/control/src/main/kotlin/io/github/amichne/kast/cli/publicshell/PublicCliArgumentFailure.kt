package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** Why a command line is not a request. [token] is the closed name that the diagnostic prints. */
internal sealed interface PublicCliArgumentFailure {
    val token: String

    /** One flag of the command line breaks a rule, so the diagnostic can name the flag and its values. */
    data class Flag(val flag: PublicCliFlag, val problem: PublicCliFlagProblem) : PublicCliArgumentFailure {
        override val token: String
            get() = problem.name
    }

    /** The command accepts the flag, but not with the other flags of this command line. */
    data class Conflict(val flag: PublicCliFlag, val combination: PublicCliCombination) : PublicCliArgumentFailure {
        override val token: String = "CONFLICTING_OPTION"
    }

    /** No command has this option. */
    data class UnknownOption(val option: PublicCliOptionSpelling) : PublicCliArgumentFailure {
        override val token: String = "UNKNOWN_OPTION"
    }
}

/** A failure of the command line as a whole. */
internal enum class PublicCliInvocationFailure : PublicCliArgumentFailure {
    INVALID_COMMAND,
    INVALID_DESCRIBE_COMMAND,
    MIXED_INPUT_MODES,
    INVALID_SOURCE,
    INVALID_SCHEMA_SELECTION,
    INVALID_JQ_OPTIONS,
    RULE_FILE_REQUIRED;

    override val token: String
        get() = name
}

internal enum class PublicCliFlagProblem {
    MISSING_VALUE,
    DUPLICATE_OPTION,
    INVALID_VALUE,
    /** The command does not accept the flag. */
    IRRELEVANT_OPTION,
}

/** The flags that a flag needs beside it. */
internal enum class PublicCliCombination(val guidance: String) {
    BIND_WITH_REQUEST("Use it with --request and a query file."),
    BIND_ONCE_PER_PARAMETER("Bind each parameter once."),
    FLOW_WITH_SEED("Use it with --impact-seed."),
    SCOPE_WITH_SEARCH("Use it with --name or --all, and without --library."),
    SEARCH_WITH_NAME("Use it with --name, and without --library."),
    LIBRARY_WITH_NAME("Use it with --name."),
    KEY_WITH_SCOPE("A key states the kind and the name. Use it with --in or --source-set."),
    FIELDS_WITH_SYMBOLS("Use it with --output symbols."),
    TRACE_WITH_SYMBOLS("--then=trace accepts only --output symbols."),
    RULE_WITH_BASELINE("Use it with --baseline."),
    BASELINE_WITH_RULE("Use it with --rule."),
    ONE_RESTORE_DECISION("Use --keep or --overwrite, not both."),
    RELATION_SCOPE_WITH_RELATION("Use it with --relation or --then=trace."),
}

internal fun PublicCliFlag.rejected(problem: PublicCliFlagProblem): Refinement.Rejected<PublicCliArgumentFailure> =
    Refinement.Rejected(PublicCliArgumentFailure.Flag(this, problem))

internal fun PublicCliFlag.missingValue() = rejected(PublicCliFlagProblem.MISSING_VALUE)

internal fun PublicCliFlag.invalidValue() = rejected(PublicCliFlagProblem.INVALID_VALUE)

internal fun PublicCliFlag.irrelevant() = rejected(PublicCliFlagProblem.IRRELEVANT_OPTION)

internal fun PublicCliFlag.conflicts(combination: PublicCliCombination): Refinement.Rejected<PublicCliArgumentFailure> =
    Refinement.Rejected(PublicCliArgumentFailure.Conflict(this, combination))

/** An unknown option as a diagnostic may repeat it: a short lower-case flag name, never a value or a path. */
internal sealed interface PublicCliOptionSpelling {
    data class Printable(val text: String) : PublicCliOptionSpelling

    data object Withheld : PublicCliOptionSpelling

    companion object {
        private val flagName = Regex("--?[a-z][a-z0-9-]{0,40}")

        fun of(option: String): PublicCliOptionSpelling = if (flagName.matches(option)) Printable(option) else Withheld
    }
}
