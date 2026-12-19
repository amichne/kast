package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal fun flagDescriptor(
    flag: PublicCliFlag,
    input: JsonObject,
    catalog: PublicToolCatalog,
    command: PublicCliCommandId,
): PublicCliFlagDescriptor {
    if (command == PublicCliCommandId.DESCRIBE) return describeFlag(flag)
    if (command == PublicCliCommandId.DIAGNOSTIC_CHECK) return diagnosticFlagDescriptor(flag, input)
    if (command.edits) return describeFlag(flag)
    val schema = QueryFlagSchemas(input, catalog).schema(flag)
    val values =
        when (flag) {
            PublicCliFlag.CATALOG -> PublicToolCatalog.entries.map { it.name.lowercase() }
            PublicCliFlag.THEN -> CliThen.entries.map { it.spelling }
            PublicCliFlag.RELATION_SOURCES -> CliRelationSources.entries.map { it.spelling }
            PublicCliFlag.RELATION_GENERATED -> CliRelationGenerated.entries.map { it.spelling }
            PublicCliFlag.OUTPUT -> listOf("symbols", "occurrences", "value-paths")
            PublicCliFlag.TEXT -> listOf("complete", "none")
            PublicCliFlag.SECTION -> listOf("input", "output", "examples")
            else -> enumSpellings(schema)
        }
    return PublicCliFlagDescriptor(
        flag.spelling,
        flag.takesValue,
        flag.repeated,
        schema,
        values,
        optionalInlineValue = flag.inlineValue,
    )
}

private class QueryFlagSchemas(private val input: JsonObject, private val catalog: PublicToolCatalog) {
    private val definitions = input.getValue("\$defs").jsonObject

    private fun property(complete: String, common: String, property: String): JsonObject? =
        ((definitions[if (catalog == PublicToolCatalog.COMPLETE) complete else common] as? JsonObject)?.get(
                "properties"
            ) as? JsonObject)
            ?.get(property) as? JsonObject

    private fun cursor(definition: String, field: String) =
        definitions[definition] as? JsonObject ?: property("ReadResultAction", "ReadResultAction", field)

    private fun destination(field: String) = property("ImpactSourceDomain", "ImpactSourceDomain", field)

    // One branch per flag keeps the mapping total; splitting it would only scatter the flags.
    @Suppress("LongMethod")
    fun schema(flag: PublicCliFlag): JsonObject? =
        when (flag) {
            PublicCliFlag.NAME -> property("SearchSource", "Search", "declaration_name")
            PublicCliFlag.NAME_MATCH -> property("SearchSource", "Search", "name_match")
            PublicCliFlag.LOCALS -> property("SearchSource", "Search", "local_declarations")
            // An enumeration accepts every kind a search accepts, and constructors.
            PublicCliFlag.KIND -> property("AllSource", "Search", "declaration_kinds")
            PublicCliFlag.DIRECTORY -> property("DirectoryScope", "Scope", "relative_directory_path")
            PublicCliFlag.SOURCE_SET -> property("DirectoryScope", "Scope", "source_set_names")
            PublicCliFlag.FIELDS -> property("SymbolsOutput", "Symbols", "fields")
            PublicCliFlag.RELATION -> property("ExpandRelation", "Relation", "relation")
            PublicCliFlag.RETAIN -> property("RunAction", "Run", "retention")
            PublicCliFlag.ACCEPTED_COMPLETENESS -> property("RunAction", "Run", "accepted_completeness")
            PublicCliFlag.DECLARED_EFFECTS ->
                definitions["DeclaredEffectSets"] as? JsonObject ?: property("RunAction", "Run", "declared_effects")
            PublicCliFlag.MAX_RESULTS -> property("ExecutionBudget", "ExecutionBudget", "max_results")
            PublicCliFlag.MAX_BYTES -> property("ExecutionBudget", "ExecutionBudget", "max_returned_bytes")
            PublicCliFlag.MAX_ELAPSED -> property("ExecutionBudget", "ExecutionBudget", "max_elapsed_ms")
            PublicCliFlag.CURSOR -> cursor("ResultCursor", "cursor")
            PublicCliFlag.EVIDENCE_CURSOR -> cursor("EvidenceCursor", "evidence_cursor")
            PublicCliFlag.DETAIL -> property("ReadResultAction", "ReadResultAction", "detail")
            PublicCliFlag.REGION -> property("ReadSourceAction", "ReadSource", "region")
            PublicCliFlag.FILE -> property("LocationSource", "LocationSource", "file")
            PublicCliFlag.OFFSET -> property("LocationSource", "LocationSource", "offset")
            PublicCliFlag.LIBRARY -> property("LibrarySource", "LibrarySource", "package_name")
            PublicCliFlag.CONTINUATION -> property("ResumeAction", "Resume", "continuation")
            PublicCliFlag.VERBOSE -> input.getValue("properties").jsonObject["verbose"] as? JsonObject
            PublicCliFlag.ALL -> definitions["AllSource"] as? JsonObject
            PublicCliFlag.FROM -> property("ResultSource", "ResultSource", "result")
            // One flag carries one seed, and only the complete catalog declares an impact source.
            PublicCliFlag.IMPACT_SEED -> definitions["ImpactProducer"] as? JsonObject
            PublicCliFlag.FLOW -> definitions["ImpactFlow"] as? JsonObject
            PublicCliFlag.VISIBILITY -> property("VisibilityPredicate", "VisibilityPredicate", "values")
            PublicCliFlag.INTERSECT -> definitions["Intersect"] as? JsonObject
            PublicCliFlag.UNION -> definitions["Union"] as? JsonObject
            PublicCliFlag.MINUS -> definitions["Difference"] as? JsonObject
            PublicCliFlag.WITH -> definitions["SemiJoinMode"] as? JsonObject
            PublicCliFlag.WITHOUT -> definitions["AntiJoinMode"] as? JsonObject
            PublicCliFlag.RELATION_IN -> destination("directory")
            PublicCliFlag.RELATION_SOURCE_SET -> destination("source_sets")
            PublicCliFlag.RELATION_SOURCES -> destination("source_policy")
            PublicCliFlag.RELATION_GENERATED -> destination("generated_sources")
            PublicCliFlag.WORKSPACE,
            PublicCliFlag.CATALOG,
            PublicCliFlag.JSON,
            PublicCliFlag.JQ,
            PublicCliFlag.JQ_TIMEOUT,
            PublicCliFlag.JQ_BYTES,
            PublicCliFlag.HELP,
            PublicCliFlag.REQUEST,
            PublicCliFlag.REF,
            PublicCliFlag.THEN,
            PublicCliFlag.OUTPUT,
            PublicCliFlag.TEXT,
            PublicCliFlag.SECTION,
            PublicCliFlag.POINTER -> null
            PublicCliFlag.PATH,
            PublicCliFlag.MAX_DIAGNOSTICS -> null
            // Presentation choices of the sites command; no query field carries them.
            PublicCliFlag.ACCOUNTED,
            PublicCliFlag.LIST_CALLABLE_REFERENCES,
            PublicCliFlag.OMIT_LINE_TEXT -> null
            // The affected command reads its base revision with git; no query field carries it.
            PublicCliFlag.BASE -> null
            // The impact command selects one of its callers rows by position; no query field carries it.
            PublicCliFlag.SEED -> null
        }
}

private fun diagnosticFlagDescriptor(flag: PublicCliFlag, input: JsonObject): PublicCliFlagDescriptor {
    val property =
        when (flag) {
            PublicCliFlag.PATH -> "relative_path"
            PublicCliFlag.MAX_DIAGNOSTICS -> "max_diagnostics"
            PublicCliFlag.CONTINUATION -> "continuation"
            PublicCliFlag.VERBOSE -> "verbose"
            else -> null
        }
    val schema = property?.let { input.getValue("properties").jsonObject[it] as? JsonObject }
    return PublicCliFlagDescriptor(flag.spelling, flag.takesValue, flag.repeated, schema)
}

private fun describeFlag(flag: PublicCliFlag): PublicCliFlagDescriptor =
    PublicCliFlagDescriptor(
        flag.spelling,
        flag.takesValue,
        flag.repeated,
        valueSpellings =
            when (flag) {
                PublicCliFlag.SECTION -> listOf("input", "output", "examples")
                PublicCliFlag.CATALOG -> PublicToolCatalog.entries.map { it.name.lowercase() }
                else -> emptyList()
            },
    )

private fun enumSpellings(schema: JsonObject?): List<String> {
    val values = schema?.get("enum") as? JsonArray ?: (schema?.get("items") as? JsonObject)?.get("enum") as? JsonArray
    return values.orEmpty().mapNotNull { value ->
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()?.replace('_', '-')
    }
}
