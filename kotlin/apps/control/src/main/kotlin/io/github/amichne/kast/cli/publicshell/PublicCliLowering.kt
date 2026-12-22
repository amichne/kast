package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal fun lowerFlags(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
): Refinement<JsonObject, PublicCliArgumentFailure> {
    for (flag in
        listOf(
            PublicCliFlag.MAX_RESULTS,
            PublicCliFlag.MAX_BYTES,
            PublicCliFlag.MAX_ELAPSED,
            PublicCliFlag.CURSOR,
            PublicCliFlag.EVIDENCE_CURSOR,
            PublicCliFlag.OFFSET,
            PublicCliFlag.MAX_DIAGNOSTICS,
        )) {
        val raw = arguments[flag]
        if (raw != null && raw.toLongOrNull() == null)
            return flag.invalidValue()
    }
    val budget =
        CliBudget(
                arguments[PublicCliFlag.MAX_ELAPSED]?.toLong(),
                arguments[PublicCliFlag.MAX_RESULTS]?.toLong(),
                arguments[PublicCliFlag.MAX_BYTES]?.toLong(),
            )
            .takeUnless { it == CliBudget() }
    if (command == PublicCliCommandId.DIAGNOSTIC_CHECK) return lowerDiagnosticFlags(arguments, budget)
    // An edit has no flag form: its declaration or body text arrives only in the request document.
    if (command.edits) return PublicCliFlag.REQUEST.missingValue()
    val output =
        when (val parsed = parseOutput(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val action =
        when (val parsed = lowerAction(command, arguments, output, budget)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    return Refinement.Refined(
        flagJson.encodeToJsonElement(CliEnvelope(action, arguments.has(PublicCliFlag.VERBOSE))).jsonObject
    )
}

private fun lowerDiagnosticFlags(
    arguments: LexicalArguments,
    budget: CliBudget?,
): Refinement<JsonObject, PublicCliArgumentFailure> =
    when (val path = arguments[PublicCliFlag.PATH]) {
        null -> PublicCliFlag.PATH.missingValue()
        else ->
            Refinement.Refined(
                flagJson
                    .encodeToJsonElement(
                        CliDiagnosticInput(
                            path,
                            arguments[PublicCliFlag.MAX_DIAGNOSTICS]?.toLong(),
                            arguments[PublicCliFlag.CONTINUATION],
                            budget,
                            arguments.has(PublicCliFlag.VERBOSE),
                        )
                    )
                    .jsonObject
            )
    }

private fun lowerAction(
    command: PublicCliCommandId,
    arguments: LexicalArguments,
    output: CliOutput?,
    budget: CliBudget?,
): Refinement<CliAction, PublicCliArgumentFailure> =
    when (command) {
        PublicCliCommandId.QUERY,
        PublicCliCommandId.QUERY_PLAN -> lowerRun(arguments, output, budget)
        PublicCliCommandId.RESULT_READ -> lowerReadResult(arguments, output, budget)
        PublicCliCommandId.RESULT_RESUME -> {
            val continuation = arguments[PublicCliFlag.CONTINUATION]
            if (continuation == null) PublicCliFlag.CONTINUATION.missingValue()
            else Refinement.Refined(CliAction.Resume(continuation, budget))
        }
        PublicCliCommandId.SOURCE_READ -> lowerReadSource(arguments, budget)
        PublicCliCommandId.DESCRIBE,
        PublicCliCommandId.DIAGNOSTIC_CHECK,
        PublicCliCommandId.DECLARED_EFFECTS_CHECK,
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY -> Refinement.Rejected(PublicCliInvocationFailure.INVALID_COMMAND)
    }

private fun lowerRun(
    arguments: LexicalArguments,
    output: CliOutput?,
    budget: CliBudget?,
): Refinement<CliAction, PublicCliArgumentFailure> {
    val source =
        when (val parsed = parseSource(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val domain =
        when (val parsed = relationDomain(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val steps =
        when (val parsed = parseSteps(arguments, domain)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val terminal =
        when (val parsed = parseTerminal(arguments, output, domain)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    if (steps.none { it is CliExpandRelation } && terminal !is CliTerminal.Trace)
        relationScopeFlags.firstOrNull(arguments::has)?.let { scope ->
            return scope.conflicts(PublicCliCombination.RELATION_SCOPE_WITH_RELATION)
        }
    val sets =
        when (val parsed = parseDeclaredEffects(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val accepted =
        when (val parsed = parseAcceptedCompleteness(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    return Refinement.Refined(
        CliAction.Run(
            source = source,
            steps = steps.takeIf { it.isNotEmpty() },
            terminalStep = terminal,
            retention = if (arguments.has(PublicCliFlag.RETAIN)) CliRetention.RETAIN else null,
            executionBudget = budget,
            declaredEffects = sets,
            acceptedCompleteness = accepted,
        )
    )
}

/** `--accepted-completeness=partial` accepts a partial answer. Without the flag a run accepts only a complete one. */
internal fun parseAcceptedCompleteness(
    arguments: LexicalArguments
): Refinement<CliAcceptedCompleteness, PublicCliArgumentFailure> {
    val raw =
        arguments[PublicCliFlag.ACCEPTED_COMPLETENESS] ?: return Refinement.Refined(CliAcceptedCompleteness.COMPLETE)
    return CliAcceptedCompleteness.entries.singleOrNull { it.spelling == raw }?.let { Refinement.Refined(it) }
        ?: PublicCliFlag.ACCEPTED_COMPLETENESS.invalidValue()
}

/**
 * `--declared-effects` applies every declared set; `--declared-effects=ID[,ID...]` applies only those, each named once.
 */
internal fun parseDeclaredEffects(
    arguments: LexicalArguments
): Refinement<QueryDeclaredEffectSetsDocument?, PublicCliArgumentFailure> {
    val raw = arguments[PublicCliFlag.DECLARED_EFFECTS] ?: return Refinement.Refined(null)
    if (raw.isEmpty()) return Refinement.Refined(QueryDeclaredEffectSetsDocument.All)
    val ids = mutableListOf<DeclaredEffectSetIdDocument>()
    for (name in raw.split(',')) when (val id = DeclaredEffectSetIdDocument.parse(name)) {
        is Refinement.Refined -> ids += id.value
        is Refinement.Rejected -> return PublicCliFlag.DECLARED_EFFECTS.invalidValue()
    }
    return when (val named = DeclaredEffectSetIdsDocument.parse(ids)) {
        is Refinement.Refined -> Refinement.Refined(QueryDeclaredEffectSetsDocument.Named(named.value))
        is Refinement.Rejected -> PublicCliFlag.DECLARED_EFFECTS.invalidValue()
    }
}

/** The flags of a relation's destination scope; [relationDomain] reads them. */
private val relationScopeFlags =
    listOf(
        PublicCliFlag.RELATION_IN,
        PublicCliFlag.RELATION_SOURCE_SET,
        PublicCliFlag.RELATION_SOURCES,
        PublicCliFlag.RELATION_GENERATED,
    )

internal fun relationDomain(arguments: LexicalArguments): Refinement<CliSourceDomain?, PublicCliArgumentFailure> {
    val sets = arguments.values(PublicCliFlag.RELATION_SOURCE_SET)
    val directory = arguments[PublicCliFlag.RELATION_IN]
    val sources =
        when (val raw = arguments[PublicCliFlag.RELATION_SOURCES]) {
            null -> null
            else ->
                CliRelationSources.entries.singleOrNull { it.spelling == raw }
                    ?: return PublicCliFlag.RELATION_SOURCES.invalidValue()
        }
    val generated =
        when (val raw = arguments[PublicCliFlag.RELATION_GENERATED]) {
            null -> null
            else ->
                CliRelationGenerated.entries.singleOrNull { it.spelling == raw }
                    ?: return PublicCliFlag.RELATION_GENERATED.invalidValue()
        }
    val filtered = sources != null || generated != null
    if (directory == null && sets.isEmpty() && !filtered) return Refinement.Refined(null)
    return Refinement.Refined(
        CliSourceDomain(
            sourceSets = sets.takeIf { it.isNotEmpty() },
            directory = directory,
            sourcePolicy = (sources ?: CliRelationSources.ALL).policy,
            generatedSources = (generated ?: CliRelationGenerated.INCLUDE).sources,
        )
    )
}

private fun parseSteps(
    arguments: LexicalArguments,
    domain: CliSourceDomain?,
): Refinement<List<CliStep>, PublicCliArgumentFailure> {
    val steps = mutableListOf<CliStep>()
    for ((flag, raw) in arguments.sequence) {
        val step =
            when (flag) {
                PublicCliFlag.RELATION ->
                    CliRelation.entries.singleOrNull { it.spelling == raw }?.let { CliExpandRelation(it, domain) }
                PublicCliFlag.VISIBILITY -> parseVisibility(raw)?.let { CliWhere(CliVisibilityPredicate(it)) }
                PublicCliFlag.INTERSECT -> CliIntersect(CliRetainedInput(raw))
                PublicCliFlag.UNION -> CliUnion(CliRetainedInput(raw))
                PublicCliFlag.MINUS -> CliDifference(CliRetainedInput(raw))
                PublicCliFlag.WITH -> CliJoin(CliJoinMode.Semi, CliRetainedInput(raw))
                PublicCliFlag.WITHOUT -> CliJoin(CliJoinMode.Anti, CliRetainedInput(raw))
                else -> continue
            } ?: return flag.invalidValue()
        steps.add(step)
    }
    return Refinement.Refined(steps)
}

/** One comma-separated list lowers to one WHERE stage; duplicate and unknown spellings reject here. */
private fun parseVisibility(raw: String): List<CliVisibility>? {
    val names = raw.split(',')
    if (names.distinct().size != names.size) return null
    return names.map { name -> CliVisibility.entries.singleOrNull { it.spelling == name } ?: return null }
}

private fun parseTerminal(
    arguments: LexicalArguments,
    output: CliOutput?,
    domain: CliSourceDomain?,
): Refinement<CliTerminal, PublicCliArgumentFailure> =
    when (arguments[PublicCliFlag.THEN]?.let { raw -> CliThen.entries.singleOrNull { it.spelling == raw } }) {
        null ->
            if (arguments.has(PublicCliFlag.THEN)) PublicCliFlag.THEN.invalidValue()
            else Refinement.Refined(CliTerminal.Emit(output))
        CliThen.TRACE ->
            when (output) {
                is CliOutput.Symbols,
                null -> Refinement.Refined(CliTerminal.Trace(output, domain))
                is CliOutput.Witness,
                CliOutput.Occurrences,
                CliOutput.ValuePaths -> PublicCliFlag.OUTPUT.conflicts(PublicCliCombination.TRACE_WITH_SYMBOLS)
            }
    }

private fun lowerReadResult(
    arguments: LexicalArguments,
    output: CliOutput?,
    budget: CliBudget?,
): Refinement<CliAction, PublicCliArgumentFailure> {
    val reference = arguments[PublicCliFlag.REF] ?: return PublicCliFlag.REF.missingValue()
    val detail =
        when (val raw = arguments[PublicCliFlag.DETAIL]) {
            null -> null
            else -> parseDetailSelector(raw) ?: return PublicCliFlag.DETAIL.invalidValue()
        }
    return Refinement.Refined(
        CliAction.ReadResult(
            reference,
            arguments[PublicCliFlag.CURSOR]?.toLong(),
            arguments[PublicCliFlag.EVIDENCE_CURSOR]?.toLong(),
            output,
            budget,
            detail,
        )
    )
}

/** Only JSON syntax is checked here; a malformed document is the one finite ingress failure. */
private fun parseDetailSelector(raw: String): JsonObject? =
    try {
        flagJson.parseToJsonElement(raw) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

private fun lowerReadSource(
    arguments: LexicalArguments,
    budget: CliBudget?,
): Refinement<CliAction, PublicCliArgumentFailure> {
    val reference = arguments[PublicCliFlag.REF] ?: return PublicCliFlag.REF.missingValue()
    val rawRegion = arguments[PublicCliFlag.REGION]
    val region = CliRegion.entries.singleOrNull { it.spelling == rawRegion }
    if (rawRegion != null && region == null) return PublicCliFlag.REGION.invalidValue()
    val text =
        when (arguments[PublicCliFlag.TEXT]) {
            null -> null
            "complete" -> CliText.Complete
            "none" -> CliText.None
            else -> return PublicCliFlag.TEXT.invalidValue()
        }
    return Refinement.Refined(CliAction.ReadSource(reference, region, text, budget))
}

private fun parseOutput(arguments: LexicalArguments): Refinement<CliOutput?, PublicCliArgumentFailure> {
    val raw = arguments[PublicCliFlag.FIELDS]
    val fields = if (raw == null) null else if (raw.isEmpty()) emptyList() else raw.split(',')
    if (
        fields != null &&
            (fields.distinct().size != fields.size ||
                fields.any { name -> CliField.entries.none { it.spelling == name } })
    )
        return PublicCliFlag.FIELDS.invalidValue()
    return when (arguments[PublicCliFlag.OUTPUT]) {
        "occurrences" -> withoutFields(fields, CliOutput.Occurrences)
        "value-paths" -> withoutFields(fields, CliOutput.ValuePaths)
        null ->
            Refinement.Refined(
                fields?.let { CliOutput.Symbols(it.map { name -> CliField.entries.single { it.spelling == name } }) }
            )
        "symbols" ->
            Refinement.Refined(
                CliOutput.Symbols(
                    fields?.map { name -> CliField.entries.single { it.spelling == name } }
                        ?: PublicToolContract.defaultQuerySymbolFields().map { field -> CliField.valueOf(field.name) }
                )
            )
        else -> PublicCliFlag.OUTPUT.invalidValue()
    }
}

/** Occurrence and value path outputs have no symbol fields, so `--fields` with either rejects. */
private fun withoutFields(
    fields: List<String>?,
    output: CliOutput,
): Refinement<CliOutput?, PublicCliArgumentFailure> =
    if (fields == null) Refinement.Refined(output)
    else PublicCliFlag.FIELDS.conflicts(PublicCliCombination.FIELDS_WITH_SYMBOLS)

/** Encodes lowered request documents; the sites command composes its queries with the same encoding. */
internal val flagJson = Json {
    encodeDefaults = false
    explicitNulls = false
}
