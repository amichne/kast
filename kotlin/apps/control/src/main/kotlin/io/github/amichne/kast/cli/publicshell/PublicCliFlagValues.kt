package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument

/** What follows a flag. Help, diagnostics and discovery read the accepted spellings from here. */
internal sealed interface PublicCliFlagValues {
    data object None : PublicCliFlagValues

    /** One of these spellings. */
    data class OneOf(val spellings: List<String>) : PublicCliFlagValues

    /** Distinct spellings of this list, separated by commas. */
    data class ListOf(val spellings: List<String>) : PublicCliFlagValues

    /** Any value of the form that [name] names. */
    data class Open(val name: String) : PublicCliFlagValues
}

/** The closed spellings of a flag, or none when its values are open. */
internal val PublicCliFlagValues.spellings: List<String>
    get() =
        when (this) {
            PublicCliFlagValues.None,
            is PublicCliFlagValues.Open -> emptyList()
            is PublicCliFlagValues.OneOf -> spellings
            is PublicCliFlagValues.ListOf -> spellings
        }

// One branch per flag keeps the mapping total; splitting it would only scatter the flags.
@Suppress("LongMethod")
internal fun PublicCliFlag.values(): PublicCliFlagValues =
    when (this) {
        PublicCliFlag.JSON,
        PublicCliFlag.HELP,
        PublicCliFlag.LOCALS,
        PublicCliFlag.RETAIN,
        PublicCliFlag.ALL,
        PublicCliFlag.ACCOUNTED,
        PublicCliFlag.LIST_CALLABLE_REFERENCES,
        PublicCliFlag.OMIT_LINE_TEXT,
        PublicCliFlag.VERBOSE -> PublicCliFlagValues.None
        PublicCliFlag.KIND -> PublicCliFlagValues.OneOf(CliAllKind.entries.map { it.spelling })
        PublicCliFlag.NAME_MATCH -> PublicCliFlagValues.OneOf(CliNameMatch.entries.map { it.name.lowercase() })
        PublicCliFlag.RELATION -> PublicCliFlagValues.OneOf(CliRelation.entries.map { it.spelling })
        PublicCliFlag.THEN -> PublicCliFlagValues.OneOf(CliThen.entries.map { it.spelling })
        PublicCliFlag.NONE -> PublicCliFlagValues.OneOf(CliAbsentFact.entries.map { it.spelling })
        PublicCliFlag.OUTPUT -> PublicCliFlagValues.OneOf(listOf("symbols", "occurrences", "value-paths"))
        PublicCliFlag.ACCEPTED_COMPLETENESS ->
            PublicCliFlagValues.OneOf(CliAcceptedCompleteness.entries.map { it.spelling })
        PublicCliFlag.FLOW -> PublicCliFlagValues.OneOf(QueryImpactFlowDocument.entries.map { it.spelling })
        PublicCliFlag.RELATION_SOURCES -> PublicCliFlagValues.OneOf(CliRelationSources.entries.map { it.spelling })
        PublicCliFlag.RELATION_GENERATED -> PublicCliFlagValues.OneOf(CliRelationGenerated.entries.map { it.spelling })
        PublicCliFlag.REGION -> PublicCliFlagValues.OneOf(CliRegion.entries.map { it.spelling })
        PublicCliFlag.TEXT -> PublicCliFlagValues.OneOf(listOf("complete", "none"))
        PublicCliFlag.FORMAT -> PublicCliFlagValues.OneOf(RuleReportFormat.entries.map { it.spelling })
        PublicCliFlag.SECTION -> PublicCliFlagValues.OneOf(listOf("input", "output", "examples"))
        PublicCliFlag.FIELDS -> PublicCliFlagValues.ListOf(CliField.entries.map { it.spelling })
        PublicCliFlag.VISIBILITY -> PublicCliFlagValues.ListOf(CliVisibility.entries.map { it.spelling })
        PublicCliFlag.MODIFIER -> PublicCliFlagValues.ListOf(CliModifier.entries.map { it.spelling })
        PublicCliFlag.MODALITY -> PublicCliFlagValues.ListOf(CliModality.entries.map { it.spelling })
        PublicCliFlag.ANNOTATION,
        PublicCliFlag.RECEIVER_TYPE,
        PublicCliFlag.PARAMETER_TYPE,
        PublicCliFlag.RETURN_TYPE -> PublicCliFlagValues.Open("CLASS")
        PublicCliFlag.PARAMETERS -> PublicCliFlagValues.Open("(TYPE, ...)")
        PublicCliFlag.WORKSPACE,
        PublicCliFlag.DIRECTORY,
        PublicCliFlag.NOT_CALLED_IN,
        PublicCliFlag.RELATION_IN -> PublicCliFlagValues.Open("DIR")
        PublicCliFlag.PROFILE,
        PublicCliFlag.RULE,
        PublicCliFlag.BASELINE -> PublicCliFlagValues.Open("FILE")
        PublicCliFlag.REQUEST -> PublicCliFlagValues.Open("FILE|-")
        PublicCliFlag.BIND -> PublicCliFlagValues.Open("NAME=VALUE")
        PublicCliFlag.EDIT -> PublicCliFlagValues.Open("PLAN_IDENTITY")
        PublicCliFlag.KEEP,
        PublicCliFlag.OVERWRITE -> PublicCliFlagValues.Open("FILE")
        PublicCliFlag.FILE,
        PublicCliFlag.PATH -> PublicCliFlagValues.Open("PATH")
        PublicCliFlag.JQ -> PublicCliFlagValues.Open("FILTER")
        PublicCliFlag.NAME,
        PublicCliFlag.SOURCE_SET,
        PublicCliFlag.RELATION_SOURCE_SET -> PublicCliFlagValues.Open("NAME")
        PublicCliFlag.REF -> PublicCliFlagValues.Open("REF")
        PublicCliFlag.LIBRARY -> PublicCliFlagValues.Open("PACKAGE")
        PublicCliFlag.KEY -> PublicCliFlagValues.Open("KEY")
        PublicCliFlag.DECLARED_EFFECTS -> PublicCliFlagValues.Open("ID,...")
        PublicCliFlag.FROM,
        PublicCliFlag.INTERSECT,
        PublicCliFlag.UNION,
        PublicCliFlag.MINUS,
        PublicCliFlag.WITH,
        PublicCliFlag.WITHOUT -> PublicCliFlagValues.Open("RESULT")
        PublicCliFlag.IMPACT_SEED -> PublicCliFlagValues.Open("SEED_JSON")
        PublicCliFlag.DETAIL -> PublicCliFlagValues.Open("SELECTOR_JSON")
        PublicCliFlag.CONTINUATION -> PublicCliFlagValues.Open("CONTINUATION")
        PublicCliFlag.BASE -> PublicCliFlagValues.Open("REVISION")
        PublicCliFlag.POINTER -> PublicCliFlagValues.Open("JSON_POINTER")
        PublicCliFlag.JQ_TIMEOUT,
        PublicCliFlag.JQ_BYTES,
        PublicCliFlag.MAX_DIAGNOSTICS,
        PublicCliFlag.OFFSET,
        PublicCliFlag.SEED,
        PublicCliFlag.MAX_RESULTS,
        PublicCliFlag.MAX_BYTES,
        PublicCliFlag.MAX_ELAPSED,
        PublicCliFlag.CURSOR,
        PublicCliFlag.EVIDENCE_CURSOR -> PublicCliFlagValues.Open("N")
    }

/** The flag as usage prints it, such as `--output symbols|occurrences|value-paths`. */
internal fun PublicCliFlag.usage(): String {
    val value =
        when (val values = values()) {
            PublicCliFlagValues.None -> return spelling
            is PublicCliFlagValues.OneOf -> values.spellings.joinToString("|")
            is PublicCliFlagValues.ListOf -> values.spellings.joinToString(",")
            is PublicCliFlagValues.Open -> values.name
        }
    return if (inlineValue == null) "$spelling $value" else "$spelling[=$value]"
}

/** The flag in the brackets that mark an optional part of a command line. */
internal fun PublicCliFlag.optionalUsage(): String = listOf("[", usage(), "]").joinToString("")

/** A flow in its CLI spelling: the contract name in lower case, with `-` for `_`. */
internal val QueryImpactFlowDocument.spelling: String
    get() = name.lowercase().replace('_', '-')
