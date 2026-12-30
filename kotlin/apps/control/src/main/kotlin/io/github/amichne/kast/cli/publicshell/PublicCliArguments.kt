package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreTargetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal sealed interface PublicCliWorkspace {
    data object Current : PublicCliWorkspace

    data class Selected(val path: String) : PublicCliWorkspace
}

internal sealed interface PublicCliCommand {
    val projection: PublicOutputProjection
        get() = PublicOutputProjection.Unfiltered

    data class Query(
        val workspace: PublicCliWorkspace,
        val input: PublicCliInput,
        val identity: PublicToolIdentity = PublicToolIdentity.QUERY_SYMBOLS,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    data class Plan(
        val workspace: PublicCliWorkspace,
        val input: PublicCliInput,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    data class Describe(
        val command: PublicCliCommandId?,
        val section: PublicCliDescribeSection,
        val selection: PublicSchemaSelection? = null,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** The schema of the JSON that one agent command prints; runs no query. */
    data class DescribeAgent(
        val command: PublicAgentCommand,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Lists each declared effect set and rule with its binding on the current read; runs no query. */
    data class DeclaredEffectsCheck(
        val workspace: PublicCliWorkspace,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Decides the rule of one committed file. [file] resolves against the caller's directory. */
    data class RuleCheck(
        val workspace: PublicCliWorkspace,
        val file: String,
        val baseline: PublicCliBaseline,
        val format: RuleReportFormat = RuleReportFormat.JSON,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Prints the baseline of one rule for the current source. */
    data class RuleBaseline(
        val workspace: PublicCliWorkspace,
        val file: String,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Shows what one recipe does to each use of a function, and writes no file. */
    data class PlanCallReplacement(
        val workspace: PublicCliWorkspace,
        val recipe: PublicCliInput.Document,
        val waivers: PublicCliWaivers = PublicCliWaivers.None,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Ends an interrupted edit: the original goes back into the file, or the file keeps what it holds. */
    data class RestoreEdit(
        val workspace: PublicCliWorkspace,
        val edit: ChangeRestoreTargetDocument,
        val changed: PublicRestoreDecision,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Runs the inspections of one IntelliJ profile. [profile] resolves against the caller's directory. */
    data class Inspect(
        val workspace: PublicCliWorkspace,
        val path: ProtocolText,
        val profile: String,
        val action: PublicInspectionAction,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Lists the reference sites of one declaration from every page of one retained references query. */
    data class Sites(
        val workspace: PublicCliWorkspace,
        val request: SitesRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Lists the uses of each declaration a diff against a base revision changes, outside the diff. */
    data class Affected(
        val workspace: PublicCliWorkspace,
        val request: AffectedRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Traces the value of one seeded call of a declaration, and names where an unproven run's paths stop. */
    data class Impact(
        val workspace: PublicCliWorkspace,
        val request: ImpactRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Lists the callers of one declaration; an unproven answer keeps its proven callers and lists source uses. */
    data class Callers(
        val workspace: PublicCliWorkspace,
        val request: CallersRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    data class Help(val command: PublicCliCommandId?) : PublicCliCommand

    data class NamespaceHelp(val namespace: PublicCliNamespace) : PublicCliCommand
}

internal enum class PublicCliNamespace(val word: String, val commands: List<PublicCliCommandId>) {
    SOURCE("source", listOf(PublicCliCommandId.SOURCE_READ)),
    RESULT("result", listOf(PublicCliCommandId.RESULT_READ)),
    DIAGNOSTIC("diagnostic", listOf(PublicCliCommandId.DIAGNOSTIC_CHECK)),
    DECLARED_EFFECTS("declared-effects", listOf(PublicCliCommandId.DECLARED_EFFECTS_CHECK)),
    INSPECTION("inspection", listOf(PublicCliCommandId.INSPECTION_RUN)),
    RULE("rule", listOf(PublicCliCommandId.RULE_CHECK, PublicCliCommandId.RULE_BASELINE)),
    EDIT(
        "edit",
        listOf(
            PublicCliCommandId.EDIT_ADD_DECLARATION,
            PublicCliCommandId.EDIT_REPLACE_BODY,
            PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT,
            PublicCliCommandId.EDIT_RESTORE,
            PublicCliCommandId.EDIT_CLEANUP,
        ),
    ),
}

@Serializable
internal enum class PublicCliCommandId(val argv: List<String>, val id: String) {
    @SerialName("query") QUERY(listOf("query"), "query"),
    @SerialName("query.plan") QUERY_PLAN(listOf("query", "plan"), "query.plan"),
    @SerialName("result.read") RESULT_READ(listOf("result", "read"), "result.read"),
    @SerialName("source.read") SOURCE_READ(listOf("source", "read"), "source.read"),
    @SerialName("diagnostic.check") DIAGNOSTIC_CHECK(listOf("diagnostic", "check"), "diagnostic.check"),
    @SerialName("declared-effects.check")
    DECLARED_EFFECTS_CHECK(listOf("declared-effects", "check"), "declared-effects.check"),
    @SerialName("inspection.run") INSPECTION_RUN(listOf("inspection", "run"), "inspection.run"),
    /** The name of the command. `PublicShellExit.RULE_VIOLATED` is its own exit status. */
    @SerialName("rule.check") RULE_CHECK(listOf("rule", "check"), "rule.check"),
    @SerialName("rule.baseline") RULE_BASELINE(listOf("rule", "baseline"), "rule.baseline"),
    @SerialName("edit.add-declaration") EDIT_ADD_DECLARATION(listOf("edit", "add-declaration"), "edit.add-declaration"),
    @SerialName("edit.replace-body") EDIT_REPLACE_BODY(listOf("edit", "replace-body"), "edit.replace-body"),
    @SerialName("edit.plan-call-replacement")
    EDIT_PLAN_CALL_REPLACEMENT(listOf("edit", "plan-call-replacement"), "edit.plan-call-replacement"),
    @SerialName("edit.restore") EDIT_RESTORE(listOf("edit", "restore"), "edit.restore"),
    @SerialName("edit.cleanup") EDIT_CLEANUP(listOf("edit", "cleanup"), "edit.cleanup"),
    @SerialName("describe") DESCRIBE(listOf("describe"), "describe"),
}

@Serializable
internal enum class PublicCliDescribeSection {
    @SerialName("inventory") INVENTORY,
    @SerialName("summary") SUMMARY,
    @SerialName("input") INPUT,
    @SerialName("output") OUTPUT,
    @SerialName("examples") EXAMPLES,
}

internal fun parsePublicCliArguments(argv: List<String>): Refinement<PublicCliCommand, PublicCliArgumentFailure> =
    when (val lexed = lexPublicCliArguments(argv)) {
        is Refinement.Rejected -> lexed
        is Refinement.Refined -> projectCommand(lexed.value)
    }

private fun projectCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val command =
        when (val lowered = lowerCommand(arguments)) {
            is Refinement.Rejected -> return lowered
            is Refinement.Refined -> lowered.value
        }
    val projection =
        when (val selected = PublicJqOptions.parse(arguments)) {
            is Refinement.Rejected -> return selected
            is Refinement.Refined -> selected.value
        }
    return when (command) {
        is PublicCliCommand.Query -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Plan -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Describe -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.DescribeAgent -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.DeclaredEffectsCheck -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.RuleCheck -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.RuleBaseline -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.PlanCallReplacement -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.RestoreEdit -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Inspect -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Sites -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Affected -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Impact -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Callers -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Help,
        is PublicCliCommand.NamespaceHelp ->
            if (projection == PublicOutputProjection.Unfiltered) Refinement.Refined(command)
            else Refinement.Rejected(PublicCliInvocationFailure.INVALID_JQ_OPTIONS)
    }
}

private fun lowerCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> =
    when (val report = PrivateReport.of(arguments.words)) {
        null -> lowerPublicCommand(arguments)
        else -> lowerReport(report, arguments)
    }

private fun lowerPublicCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val command = findCommand(arguments)
    if (command == null) return missingCommand(arguments)
    arguments.options.keys
        .firstOrNull { !it.accepts(command) }
        ?.let { flag ->
            return flag.irrelevant()
        }
    if (arguments.has(PublicCliFlag.HELP)) return Refinement.Refined(PublicCliCommand.Help(command))
    if (command == PublicCliCommandId.DESCRIBE) return describeCommand(arguments)
    if (command == PublicCliCommandId.RULE_CHECK) return ruleCheckCommand(arguments)
    if (command == PublicCliCommandId.RULE_BASELINE) return ruleBaselineCommand(arguments)
    if (arguments.words != command.argv) return Refinement.Rejected(PublicCliInvocationFailure.INVALID_COMMAND)
    if (
        command !in setOf(PublicCliCommandId.QUERY, PublicCliCommandId.QUERY_PLAN) &&
            arguments.values(PublicCliFlag.REF).size > 1
    )
        return PublicCliFlag.REF.rejected(PublicCliFlagProblem.DUPLICATE_OPTION)
    return executionCommand(command, arguments)
}

internal fun selectedWorkspace(arguments: LexicalArguments): PublicCliWorkspace =
    arguments[PublicCliFlag.WORKSPACE]?.let(PublicCliWorkspace::Selected) ?: PublicCliWorkspace.Current

private fun findCommand(arguments: LexicalArguments): PublicCliCommandId? =
    PublicCliCommandId.entries
        .sortedByDescending { it.argv.size }
        .firstOrNull { arguments.words.take(it.argv.size) == it.argv }

private fun missingCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val namespace = PublicCliNamespace.entries.singleOrNull { arguments.words == listOf(it.word) }
    return when {
        !arguments.has(PublicCliFlag.HELP) -> Refinement.Rejected(PublicCliInvocationFailure.INVALID_COMMAND)
        arguments.words.isEmpty() -> Refinement.Refined(PublicCliCommand.Help(null))
        namespace != null && arguments.options.keys.all { it in processFlags } ->
            Refinement.Refined(PublicCliCommand.NamespaceHelp(namespace))
        else -> Refinement.Rejected(PublicCliInvocationFailure.INVALID_COMMAND)
    }
}

private fun executionCommand(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val workspace = selectedWorkspace(arguments)
    if (command == PublicCliCommandId.DECLARED_EFFECTS_CHECK) {
        return Refinement.Refined(PublicCliCommand.DeclaredEffectsCheck(workspace))
    }
    if (command == PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT) return callReplacementCommand(workspace, arguments)
    if (command == PublicCliCommandId.EDIT_RESTORE) return editRestoreArguments(workspace, arguments)
    if (command == PublicCliCommandId.INSPECTION_RUN)
        return inspectionArguments(workspace, arguments, PublicInspectionAction.REPORT)
    if (command == PublicCliCommandId.EDIT_CLEANUP)
        return inspectionArguments(workspace, arguments, PublicInspectionAction.CLEAN_UP)
    val input =
        when (val parsed = commandInput(command, arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    return Refinement.Refined(
        if (command == PublicCliCommandId.QUERY_PLAN) PublicCliCommand.Plan(workspace, input)
        else PublicCliCommand.Query(workspace, input, command.toolIdentity())
    )
}

internal fun PublicCliCommandId.toolIdentity(): PublicToolIdentity =
    when (this) {
        PublicCliCommandId.DIAGNOSTIC_CHECK -> PublicToolIdentity.CHECK_DIAGNOSTICS
        PublicCliCommandId.EDIT_ADD_DECLARATION -> PublicToolIdentity.ADD_DECLARATION
        PublicCliCommandId.EDIT_REPLACE_BODY -> PublicToolIdentity.REPLACE_BODY
        PublicCliCommandId.QUERY,
        PublicCliCommandId.QUERY_PLAN,
        PublicCliCommandId.RESULT_READ,
        PublicCliCommandId.SOURCE_READ,
        PublicCliCommandId.DECLARED_EFFECTS_CHECK,
        PublicCliCommandId.RULE_CHECK,
        PublicCliCommandId.RULE_BASELINE,
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT,
        PublicCliCommandId.EDIT_RESTORE,
        PublicCliCommandId.INSPECTION_RUN,
        PublicCliCommandId.EDIT_CLEANUP,
        PublicCliCommandId.DESCRIBE -> PublicToolIdentity.QUERY_SYMBOLS
    }

internal fun requestDocument(request: String): PublicCliInput.Document =
    if (request == "-") PublicCliInput.Stdin else PublicCliInput.File(request)

/** The commands that take their request only as a document. */
internal val PublicCliCommandId.takesOnlyRequest: Boolean
    get() = edits || this == PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT

/** The commands that run an inspection profile. */
internal val PublicCliCommandId.inspects: Boolean
    get() = this == PublicCliCommandId.INSPECTION_RUN || this == PublicCliCommandId.EDIT_CLEANUP

/** The controlled edits that a public command makes. */
internal val PublicCliCommandId.edits: Boolean
    get() = this == PublicCliCommandId.EDIT_ADD_DECLARATION || this == PublicCliCommandId.EDIT_REPLACE_BODY

private fun commandInput(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
): Refinement<PublicCliInput, PublicCliArgumentFailure> {
    val request = arguments[PublicCliFlag.REQUEST]
    if (request == null) {
        if (arguments.has(PublicCliFlag.BIND))
            return PublicCliFlag.BIND.conflicts(PublicCliCombination.BIND_WITH_REQUEST)
        return when (val lowered = lowerFlags(command, arguments)) {
            is Refinement.Rejected -> lowered
            is Refinement.Refined -> Refinement.Refined(PublicCliInput.Lowered(lowered.value))
        }
    }
    if (arguments.options.keys.any { it !in processFlags + setOf(PublicCliFlag.REQUEST, PublicCliFlag.BIND) })
        return Refinement.Rejected(PublicCliInvocationFailure.MIXED_INPUT_MODES)
    if (request.isEmpty()) return PublicCliFlag.REQUEST.invalidValue()
    val document = requestDocument(request)
    if (!arguments.has(PublicCliFlag.BIND)) return Refinement.Refined(document)
    return when (val bindings = QueryParameterBindings.parse(arguments.values(PublicCliFlag.BIND))) {
        is Refinement.Refined -> Refinement.Refined(PublicCliInput.Bound(document, bindings.value))
        is Refinement.Rejected -> bindings
    }
}

private fun describeCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val selected =
        when (arguments.words.size) {
            1 -> null
            2 ->
                PublicCliCommandId.entries.singleOrNull { it.id == arguments.words[1] }
                    ?: return PublicAgentCommand.parse(arguments.words[1])?.let { describeAgent(arguments, it) }
                        ?: Refinement.Rejected(PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND)
            else -> return Refinement.Rejected(PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND)
        }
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
                requireNotNull(arguments[PublicCliFlag.POINTER]),
                arguments[PublicCliFlag.CURSOR] ?: "0",
                arguments[PublicCliFlag.MAX_RESULTS] ?: "16",
                arguments[PublicCliFlag.MAX_BYTES] ?: "16384",
            )
    ) {
        is Refinement.Rejected -> selection
        is Refinement.Refined -> Refinement.Refined(PublicCliCommand.Describe(selected, section, selection.value))
    }
}
