package io.github.amichne.kast.cli.publicshell

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal fun flagDescriptor(
    flag: PublicCliFlag,
    input: JsonObject,
    command: PublicCliCommandId,
): PublicCliFlagDescriptor {
    if (command == PublicCliCommandId.DESCRIBE) return describeFlag(flag)
    if (command == PublicCliCommandId.DIAGNOSTIC_CHECK) return diagnosticFlagDescriptor(flag, input)
    if (command.takesOnlyRequest || command.inspects || command == PublicCliCommandId.EDIT_RESTORE)
        return describeFlag(flag)
    val schema = QueryFlagSchemas(input).schema(flag)
    return PublicCliFlagDescriptor(
        flag.spelling,
        flag.takesValue,
        flag.repeated,
        schema,
        flag.values().spellings,
        optionalInlineValue = flag.inlineValue,
    )
}

private class QueryFlagSchemas(private val input: JsonObject) {
    private val definitions = input.getValue("\$defs").jsonObject

    private fun property(definition: String, property: String): JsonObject? =
        ((definitions[definition] as? JsonObject)?.get("properties") as? JsonObject)?.get(property) as? JsonObject

    private fun destination(field: String) = property("ImpactSourceDomain", field)

    // One branch per flag keeps the mapping total; splitting it would only scatter the flags.
    @Suppress("LongMethod")
    fun schema(flag: PublicCliFlag): JsonObject? =
        when (flag) {
            PublicCliFlag.NAME -> property("SearchSource", "declaration_name")
            PublicCliFlag.NAME_MATCH -> property("SearchSource", "name_match")
            PublicCliFlag.LOCALS -> property("SearchSource", "local_declarations")
            // An enumeration accepts every kind a search accepts, and constructors.
            PublicCliFlag.KIND -> property("AllSource", "declaration_kinds")
            PublicCliFlag.DIRECTORY -> property("DirectoryScope", "relative_directory_path")
            PublicCliFlag.SOURCE_SET -> property("DirectoryScope", "source_set_names")
            PublicCliFlag.FIELDS -> property("SymbolsOutput", "fields")
            PublicCliFlag.RELATION -> property("ExpandRelation", "relation")
            PublicCliFlag.RETAIN -> property("RunAction", "retention")
            PublicCliFlag.ACCEPTED_COMPLETENESS -> property("RunAction", "accepted_completeness")
            PublicCliFlag.DECLARED_EFFECTS -> definitions["DeclaredEffectSets"] as? JsonObject
            PublicCliFlag.MAX_RESULTS -> property("ExecutionBudget", "max_results")
            PublicCliFlag.MAX_BYTES -> property("ExecutionBudget", "max_returned_bytes")
            PublicCliFlag.MAX_ELAPSED -> property("ExecutionBudget", "max_elapsed_ms")
            PublicCliFlag.CURSOR -> definitions["ResultCursor"] as? JsonObject
            PublicCliFlag.EVIDENCE_CURSOR -> definitions["EvidenceCursor"] as? JsonObject
            PublicCliFlag.DETAIL -> property("ReadResultAction", "detail")
            PublicCliFlag.REGION -> property("ReadSourceAction", "region")
            PublicCliFlag.FILE -> property("LocationSource", "file")
            PublicCliFlag.OFFSET -> property("LocationSource", "offset")
            PublicCliFlag.LIBRARY -> property("LibrarySource", "package_name")
            PublicCliFlag.KEY -> property("DeclarationKeySource", "declaration_key")
            PublicCliFlag.VERBOSE -> input.getValue("properties").jsonObject["verbose"] as? JsonObject
            PublicCliFlag.ALL -> definitions["AllSource"] as? JsonObject
            PublicCliFlag.FROM -> property("ResultSource", "result")
            // One flag carries one seed.
            PublicCliFlag.IMPACT_SEED -> definitions["ImpactProducer"] as? JsonObject
            PublicCliFlag.FLOW -> definitions["ImpactFlow"] as? JsonObject
            PublicCliFlag.VISIBILITY -> property("VisibilityPredicate", "values")
            PublicCliFlag.ANNOTATION -> property("AnnotationPredicate", "class_name")
            PublicCliFlag.MODIFIER -> property("ModifierPredicate", "values")
            PublicCliFlag.MODALITY -> property("ModalityPredicate", "values")
            PublicCliFlag.RECEIVER_TYPE,
            PublicCliFlag.PARAMETER_TYPE,
            PublicCliFlag.RETURN_TYPE -> property("DeclaredTypePredicate", "class_name")
            PublicCliFlag.PARAMETERS -> property("ParametersPredicate", "list")
            PublicCliFlag.NONE -> property("NonePredicate", "fact")
            PublicCliFlag.NOT_CALLED_IN -> property("NotCalledInPredicate", "expansion_scope")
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
            PublicCliFlag.MAX_DIAGNOSTICS,
            PublicCliFlag.CONTINUATION -> null
            // Presentation choices of the sites command; no query field carries them.
            PublicCliFlag.ACCOUNTED,
            PublicCliFlag.LIST_CALLABLE_REFERENCES,
            PublicCliFlag.OMIT_LINE_TEXT -> null
            // A binding fills a parameter of a query file; the request that Kast admits has the value in its place.
            PublicCliFlag.BIND -> null
            // A restore names a stored edit and its file; no query field carries them.
            PublicCliFlag.EDIT,
            PublicCliFlag.KEEP,
            PublicCliFlag.OVERWRITE -> null
            // The commands about a rule or an inspection profile read these files; no query field carries them.
            PublicCliFlag.PROFILE,
            PublicCliFlag.RULE,
            PublicCliFlag.BASELINE -> null
            // A presentation choice of the rule check command; no query field carries it.
            PublicCliFlag.FORMAT -> null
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
        valueSpellings = flag.values().spellings,
    )
