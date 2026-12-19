package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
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
        val catalog: PublicToolCatalog,
        val workspace: PublicCliWorkspace,
        val input: PublicCliInput,
        val identity: PublicToolIdentity = PublicToolIdentity.QUERY_SYMBOLS,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    data class Plan(
        val catalog: PublicToolCatalog,
        val workspace: PublicCliWorkspace,
        val input: PublicCliInput,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    data class Describe(
        val catalog: PublicToolCatalog,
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

    /** Lists the reference sites of one declaration from every page of one retained references query. */
    data class Sites(
        val catalog: PublicToolCatalog,
        val workspace: PublicCliWorkspace,
        val request: SitesRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Lists the uses of each declaration a diff against a base revision changes, outside the diff. */
    data class Affected(
        val catalog: PublicToolCatalog,
        val workspace: PublicCliWorkspace,
        val request: AffectedRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Traces the value of one seeded call of a declaration, and names where an unproven run's paths stop. */
    data class Impact(
        val catalog: PublicToolCatalog,
        val workspace: PublicCliWorkspace,
        val request: ImpactRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    /** Lists the callers of one declaration; an unproven answer keeps its proven callers and lists source uses. */
    data class Callers(
        val catalog: PublicToolCatalog,
        val workspace: PublicCliWorkspace,
        val request: CallersRequest,
        override val projection: PublicOutputProjection = PublicOutputProjection.Unfiltered,
    ) : PublicCliCommand

    data class Help(val command: PublicCliCommandId?) : PublicCliCommand

    data class NamespaceHelp(val namespace: PublicCliNamespace) : PublicCliCommand
}

internal enum class PublicCliNamespace(val word: String, val commands: List<PublicCliCommandId>) {
    SOURCE("source", listOf(PublicCliCommandId.SOURCE_READ)),
    RESULT("result", listOf(PublicCliCommandId.RESULT_READ, PublicCliCommandId.RESULT_RESUME)),
    DIAGNOSTIC("diagnostic", listOf(PublicCliCommandId.DIAGNOSTIC_CHECK)),
    DECLARED_EFFECTS("declared-effects", listOf(PublicCliCommandId.DECLARED_EFFECTS_CHECK)),
    EDIT("edit", listOf(PublicCliCommandId.EDIT_ADD_DECLARATION, PublicCliCommandId.EDIT_REPLACE_BODY)),
}

@Serializable
internal enum class PublicCliCommandId(val argv: List<String>, val id: String) {
    @SerialName("query") QUERY(listOf("query"), "query"),
    @SerialName("query.plan") QUERY_PLAN(listOf("query", "plan"), "query.plan"),
    @SerialName("query.sites") QUERY_SITES(listOf("query", "sites"), "query.sites"),
    @SerialName("query.affected") QUERY_AFFECTED(listOf("query", "affected"), "query.affected"),
    @SerialName("query.impact") QUERY_IMPACT(listOf("query", "impact"), "query.impact"),
    @SerialName("query.callers") QUERY_CALLERS(listOf("query", "callers"), "query.callers"),
    @SerialName("result.read") RESULT_READ(listOf("result", "read"), "result.read"),
    @SerialName("result.resume") RESULT_RESUME(listOf("result", "resume"), "result.resume"),
    @SerialName("source.read") SOURCE_READ(listOf("source", "read"), "source.read"),
    @SerialName("diagnostic.check") DIAGNOSTIC_CHECK(listOf("diagnostic", "check"), "diagnostic.check"),
    @SerialName("declared-effects.check")
    DECLARED_EFFECTS_CHECK(listOf("declared-effects", "check"), "declared-effects.check"),
    @SerialName("edit.add-declaration") EDIT_ADD_DECLARATION(listOf("edit", "add-declaration"), "edit.add-declaration"),
    @SerialName("edit.replace-body") EDIT_REPLACE_BODY(listOf("edit", "replace-body"), "edit.replace-body"),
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

internal enum class PublicCliArgumentFailure {
    INVALID_COMMAND,
    UNKNOWN_OPTION,
    MISSING_VALUE,
    DUPLICATE_OPTION,
    INVALID_VALUE,
    MIXED_INPUT_MODES,
    INVALID_SOURCE,
    IRRELEVANT_OPTION,
    INVALID_FIELDS,
    FIELDS_WITH_OCCURRENCES,
    INVALID_SCHEMA_SELECTION,
    INVALID_JQ_OPTIONS,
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
        is PublicCliCommand.Sites -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Affected -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Impact -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Callers -> Refinement.Refined(command.copy(projection = projection))
        is PublicCliCommand.Help,
        is PublicCliCommand.NamespaceHelp ->
            if (projection == PublicOutputProjection.Unfiltered) Refinement.Refined(command)
            else Refinement.Rejected(PublicCliArgumentFailure.INVALID_JQ_OPTIONS)
    }
}

private fun lowerCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val command = findCommand(arguments)
    if (command == null) return missingCommand(arguments)
    if (arguments.options.keys.any { !it.accepts(command) })
        return Refinement.Rejected(PublicCliArgumentFailure.IRRELEVANT_OPTION)
    if (arguments.has(PublicCliFlag.HELP)) return Refinement.Refined(PublicCliCommand.Help(command))
    val catalog =
        when (arguments[PublicCliFlag.CATALOG]) {
            null,
            "complete" -> PublicToolCatalog.COMPLETE
            "common" -> PublicToolCatalog.COMMON
            else -> return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
        }
    if (command == PublicCliCommandId.DESCRIBE) return describeCommand(arguments, catalog)
    if (arguments.words != command.argv) return Refinement.Rejected(PublicCliArgumentFailure.INVALID_COMMAND)
    if (
        command !in setOf(PublicCliCommandId.QUERY, PublicCliCommandId.QUERY_PLAN) &&
            arguments.values(PublicCliFlag.REF).size > 1
    )
        return Refinement.Rejected(PublicCliArgumentFailure.DUPLICATE_OPTION)
    return executionCommand(command, arguments, catalog)
}

private fun findCommand(arguments: LexicalArguments): PublicCliCommandId? =
    PublicCliCommandId.entries
        .sortedByDescending { it.argv.size }
        .firstOrNull { arguments.words.take(it.argv.size) == it.argv }

private fun missingCommand(arguments: LexicalArguments): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val namespace = PublicCliNamespace.entries.singleOrNull { arguments.words == listOf(it.word) }
    return when {
        !arguments.has(PublicCliFlag.HELP) -> Refinement.Rejected(PublicCliArgumentFailure.INVALID_COMMAND)
        arguments.words.isEmpty() -> Refinement.Refined(PublicCliCommand.Help(null))
        namespace != null && arguments.options.keys.all { it in processFlags } ->
            Refinement.Refined(PublicCliCommand.NamespaceHelp(namespace))
        else -> Refinement.Rejected(PublicCliArgumentFailure.INVALID_COMMAND)
    }
}

private fun executionCommand(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val workspace = arguments[PublicCliFlag.WORKSPACE]?.let(PublicCliWorkspace::Selected) ?: PublicCliWorkspace.Current
    if (command == PublicCliCommandId.DECLARED_EFFECTS_CHECK) {
        return Refinement.Refined(PublicCliCommand.DeclaredEffectsCheck(workspace))
    }
    if (command == PublicCliCommandId.QUERY_SITES) return sitesCommand(arguments, catalog, workspace)
    if (command == PublicCliCommandId.QUERY_AFFECTED) return affectedCommand(arguments, catalog, workspace)
    if (command == PublicCliCommandId.QUERY_IMPACT) return impactCommand(arguments, catalog, workspace)
    if (command == PublicCliCommandId.QUERY_CALLERS) return callersCommand(arguments, catalog, workspace)
    val input =
        when (val parsed = commandInput(command, arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    return Refinement.Refined(
        if (command == PublicCliCommandId.QUERY_PLAN) PublicCliCommand.Plan(catalog, workspace, input)
        else PublicCliCommand.Query(catalog, workspace, input, command.toolIdentity())
    )
}

internal fun PublicCliCommandId.toolIdentity(): PublicToolIdentity =
    when (this) {
        PublicCliCommandId.DIAGNOSTIC_CHECK -> PublicToolIdentity.CHECK_DIAGNOSTICS
        PublicCliCommandId.EDIT_ADD_DECLARATION -> PublicToolIdentity.ADD_DECLARATION
        PublicCliCommandId.EDIT_REPLACE_BODY -> PublicToolIdentity.REPLACE_BODY
        PublicCliCommandId.QUERY,
        PublicCliCommandId.QUERY_PLAN,
        PublicCliCommandId.QUERY_SITES,
        PublicCliCommandId.QUERY_AFFECTED,
        PublicCliCommandId.QUERY_IMPACT,
        PublicCliCommandId.QUERY_CALLERS,
        PublicCliCommandId.RESULT_READ,
        PublicCliCommandId.RESULT_RESUME,
        PublicCliCommandId.SOURCE_READ,
        PublicCliCommandId.DECLARED_EFFECTS_CHECK,
        PublicCliCommandId.DESCRIBE -> PublicToolIdentity.QUERY_SYMBOLS
    }

/** The controlled edits that a public command makes; each takes only a request document. */
internal val PublicCliCommandId.edits: Boolean
    get() = this == PublicCliCommandId.EDIT_ADD_DECLARATION || this == PublicCliCommandId.EDIT_REPLACE_BODY

private fun commandInput(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
): Refinement<PublicCliInput, PublicCliArgumentFailure> {
    val request = arguments[PublicCliFlag.REQUEST]
    if (request == null)
        return when (val lowered = lowerFlags(command, arguments)) {
            is Refinement.Rejected -> lowered
            is Refinement.Refined -> Refinement.Refined(PublicCliInput.Lowered(lowered.value))
        }
    if (arguments.options.keys.any { it !in processFlags && it != PublicCliFlag.REQUEST })
        return Refinement.Rejected(PublicCliArgumentFailure.MIXED_INPUT_MODES)
    if (request.isEmpty()) return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
    return Refinement.Refined(if (request == "-") PublicCliInput.Stdin else PublicCliInput.File(request))
}

private fun describeCommand(
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val selected =
        when (arguments.words.size) {
            1 -> null
            2 ->
                PublicCliCommandId.entries.singleOrNull { it.id == arguments.words[1] }
                    ?: return PublicAgentCommand.parse(arguments.words[1])?.let { describeAgent(arguments, it) }
                        ?: Refinement.Rejected(PublicCliArgumentFailure.INVALID_COMMAND)
            else -> return Refinement.Rejected(PublicCliArgumentFailure.INVALID_COMMAND)
        }
    val section =
        when (arguments[PublicCliFlag.SECTION]) {
            null -> if (selected == null) PublicCliDescribeSection.INVENTORY else PublicCliDescribeSection.SUMMARY
            "input" -> PublicCliDescribeSection.INPUT
            "output" -> PublicCliDescribeSection.OUTPUT
            "examples" -> PublicCliDescribeSection.EXAMPLES
            else -> return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
        }
    if (selected == null && section != PublicCliDescribeSection.INVENTORY)
        return Refinement.Rejected(PublicCliArgumentFailure.INVALID_COMMAND)
    return describeSelection(arguments, catalog, selected, section)
}

/** An agent command has one section, its output schema, which `--section output` may name. */
private fun describeAgent(
    arguments: LexicalArguments,
    command: PublicAgentCommand,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val browseFlags =
        setOf(PublicCliFlag.POINTER, PublicCliFlag.CURSOR, PublicCliFlag.MAX_RESULTS, PublicCliFlag.MAX_BYTES)
    if (arguments.options.keys.any { it in browseFlags })
        return Refinement.Rejected(PublicCliArgumentFailure.INVALID_SCHEMA_SELECTION)
    return when (arguments[PublicCliFlag.SECTION]) {
        null,
        "output" -> Refinement.Refined(PublicCliCommand.DescribeAgent(command))
        else -> Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
    }
}

private fun describeSelection(
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
    selected: PublicCliCommandId?,
    section: PublicCliDescribeSection,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val browseFlags =
        setOf(PublicCliFlag.POINTER, PublicCliFlag.CURSOR, PublicCliFlag.MAX_RESULTS, PublicCliFlag.MAX_BYTES)
    if (arguments.options.keys.none { it in browseFlags })
        return Refinement.Refined(PublicCliCommand.Describe(catalog, selected, section))
    if (
        section !in setOf(PublicCliDescribeSection.INPUT, PublicCliDescribeSection.OUTPUT) ||
            !arguments.has(PublicCliFlag.POINTER)
    )
        return Refinement.Rejected(PublicCliArgumentFailure.INVALID_SCHEMA_SELECTION)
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
        is Refinement.Refined ->
            Refinement.Refined(PublicCliCommand.Describe(catalog, selected, section, selection.value))
    }
}
