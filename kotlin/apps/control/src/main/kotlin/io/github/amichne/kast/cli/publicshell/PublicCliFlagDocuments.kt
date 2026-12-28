package io.github.amichne.kast.cli.publicshell

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// These DTOs only encode flag ingress. They establish no semantic validity or authority.
@Serializable internal data class CliEnvelope(val request: CliAction, val verbose: Boolean = false)

@Serializable
internal data class CliDiagnosticInput(
    @SerialName("relative_path") val relativePath: String,
    @SerialName("max_diagnostics") val maxDiagnostics: Long?,
    val continuation: String?,
    @SerialName("execution_budget") val executionBudget: CliBudget?,
    val verbose: Boolean,
)

@Serializable
internal sealed interface CliAction {
    @Serializable
    @SerialName("RUN")
    data class Run(
        val source: CliSource,
        val steps: List<CliStep>?,
        @SerialName("terminal_step") val terminalStep: CliTerminal,
        val retention: CliRetention?,
        @SerialName("execution_budget") val executionBudget: CliBudget?,
        @SerialName("declared_effects")
        val declaredEffects: io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument? = null,
        @SerialName("accepted_completeness")
        val acceptedCompleteness: CliAcceptedCompleteness = CliAcceptedCompleteness.COMPLETE,
    ) : CliAction

    @Serializable
    @SerialName("READ_RESULT")
    data class ReadResult(
        val result: String,
        val cursor: Long?,
        @SerialName("evidence_cursor") val evidenceCursor: Long?,
        val output: CliOutput?,
        @SerialName("execution_budget") val executionBudget: CliBudget?,
        /** An issued detail selector, copied unchanged; public tool admission owns its schema and authority. */
        val detail: JsonObject? = null,
    ) : CliAction

    @Serializable
    @SerialName("RESUME")
    data class Resume(val continuation: String, @SerialName("execution_budget") val executionBudget: CliBudget?) :
        CliAction

    @Serializable
    @SerialName("READ_SOURCE")
    data class ReadSource(
        @SerialName("candidate_ref") val candidateRef: String,
        val region: CliRegion?,
        val text: CliText?,
        @SerialName("execution_budget") val executionBudget: CliBudget?,
    ) : CliAction
}

@Serializable
internal sealed interface CliSource {
    @Serializable
    @SerialName("SEARCH_DECLARATIONS")
    data class Search(
        @SerialName("declaration_name") val declarationName: String,
        @SerialName("name_match") val nameMatch: CliNameMatch?,
        @SerialName("local_declarations") val localDeclarations: CliLocalDeclarations?,
        @SerialName("declaration_kinds") val declarationKinds: List<CliKind>?,
        val scope: CliDirectory?,
    ) : CliSource

    @Serializable
    @SerialName("IMPACT")
    data class Impact(
        val seeds: List<io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument>,
        @Required val domain: CliWorkspaceScope = CliWorkspaceScope(),
        @Required
        val flow: io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument =
            io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument.KOTLIN_FORWARD_V1,
        @Required
        val declarations: List<io.github.amichne.kast.protocol.contract.QueryImpactDeclarationDocument> = emptyList(),
        @Required val models: List<io.github.amichne.kast.protocol.contract.ImpactRequestedModelDocument> = emptyList(),
    ) : CliSource

    /** Compiled dependency declarations. Source scopes have no meaning, so this variant carries none. */
    @Serializable
    @SerialName("SEARCH_LIBRARY")
    data class Library(
        @SerialName("declaration_name") val declarationName: String,
        @SerialName("package_name") val packageName: String,
    ) : CliSource

    /** The key of a source declaration. Its scope only selects one of several declarations with the same key. */
    @Serializable
    @SerialName("DECLARATION_KEY")
    data class DeclarationKey(@SerialName("declaration_key") val declarationKey: String, val scope: CliDirectory?) :
        CliSource

    @Serializable
    @SerialName("SYMBOL_REFS")
    data class References(@SerialName("symbol_refs") val symbolRefs: List<String>) : CliSource

    @Serializable
    @SerialName("ALL_DECLARATIONS")
    data class All(@SerialName("declaration_kinds") val declarationKinds: List<CliAllKind>?, val scope: CliDirectory?) :
        CliSource

    /** An issued retained-result reference, copied unchanged; restoration checks its basis and coverage. */
    @Serializable @SerialName("RESULT") data class Result(val result: String) : CliSource

    @Serializable @SerialName("AT_LOCATION") data class Location(val file: String, val offset: Long) : CliSource
}

@Serializable internal data class CliWorkspaceScope(@Required val type: String = "WORKSPACE")

@Serializable
internal data class CliDirectory(
    @SerialName("relative_directory_path") val relativeDirectoryPath: String,
    @SerialName("source_set_names") val sourceSetNames: List<String>?,
    @Required val type: String = "DIRECTORY",
)

@Serializable
internal data class CliBudget(
    @SerialName("max_elapsed_ms") val maxElapsedMs: Long? = null,
    @SerialName("max_results") val maxResults: Long? = null,
    @SerialName("max_returned_bytes") val maxReturnedBytes: Long? = null,
)

/** Ordered pipeline stages. Set and join stages name one retained right operand; admission owns coverage proof. */
@Serializable internal sealed interface CliStep

@Serializable
@SerialName("EXPAND_RELATION")
internal data class CliExpandRelation(
    val relation: CliRelation,
    @SerialName("expansion_scope") val expansionScope: CliSourceDomain? = null,
) : CliStep

/** A relation destination domain. Omission keeps WORKSPACE; admission owns path and source-set validity. */
@Serializable
internal data class CliSourceDomain(
    @SerialName("source_sets") val sourceSets: List<String>?,
    val directory: String?,
    @SerialName("source_policy") val sourcePolicy: CliSourcePolicy,
    @SerialName("generated_sources") val generatedSources: CliGeneratedSources,
    @Required val type: String = "SOURCE_DOMAIN",
)

@Serializable
internal enum class CliSourcePolicy {
    PRODUCTION_ONLY,
    TEST_ONLY,
    PRODUCTION_AND_TEST,
}

/** The spellings of `--relation-sources`: the axis the flag selects, with one value per source policy. */
internal enum class CliRelationSources(val spelling: String, val policy: CliSourcePolicy) {
    PRODUCTION("production", CliSourcePolicy.PRODUCTION_ONLY),
    TEST("test", CliSourcePolicy.TEST_ONLY),
    ALL("all", CliSourcePolicy.PRODUCTION_AND_TEST),
}

/** The spellings of `--relation-generated`. */
internal enum class CliRelationGenerated(val spelling: String, val sources: CliGeneratedSources) {
    EXCLUDE("exclude", CliGeneratedSources.EXCLUDE),
    INCLUDE("include", CliGeneratedSources.INCLUDE),
}

/** The spellings of `--then`: the only stage after the query that a flag selects. Without it, the query emits. */
internal enum class CliThen(val spelling: String) {
    TRACE("trace")
}

@Serializable
internal enum class CliGeneratedSources {
    INCLUDE,
    EXCLUDE,
}

@Serializable @SerialName("WHERE") internal data class CliWhere(val predicate: CliVisibilityPredicate) : CliStep

@Serializable
internal data class CliVisibilityPredicate(
    val values: List<CliVisibility>,
    @Required val type: String = "VISIBILITY",
)

@Serializable internal data class CliRetainedInput(val result: String, @Required val type: String = "RESULT")

@Serializable @SerialName("INTERSECT") internal data class CliIntersect(val right: CliRetainedInput) : CliStep

@Serializable @SerialName("UNION") internal data class CliUnion(val right: CliRetainedInput) : CliStep

@Serializable @SerialName("DIFFERENCE") internal data class CliDifference(val right: CliRetainedInput) : CliStep

@Serializable
@SerialName("JOIN")
internal data class CliJoin(val mode: CliJoinMode, val right: CliRetainedInput) : CliStep

@Serializable
internal sealed interface CliJoinMode {
    @Serializable @SerialName("SEMI") data object Semi : CliJoinMode

    @Serializable @SerialName("ANTI") data object Anti : CliJoinMode
}

@Serializable
internal enum class CliVisibility(val spelling: String) {
    PUBLIC("public"),
    PROTECTED("protected"),
    INTERNAL("internal"),
    PRIVATE("private"),
    LOCAL("local"),
}

@Serializable
internal sealed interface CliTerminal {
    @Serializable @SerialName("EMIT") data class Emit(val output: CliOutput?) : CliTerminal

    @Serializable
    @SerialName("TRACE")
    data class Trace(
        val output: CliOutput?,
        @SerialName("expansion_scope") val expansionScope: CliSourceDomain? = null,
    ) : CliTerminal
}

@Serializable
internal sealed interface CliOutput {
    @Serializable @SerialName("SYMBOLS") data class Symbols(val fields: List<CliField>) : CliOutput

    @Serializable
    @SerialName("IMPACT_WITNESS")
    data class Witness(val section: io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument) : CliOutput

    @Serializable @SerialName("OCCURRENCES") data object Occurrences : CliOutput

    @Serializable @SerialName("VALUE_PATHS") data object ValuePaths : CliOutput
}

@Serializable
internal sealed interface CliText {
    @Serializable @SerialName("COMPLETE") data object Complete : CliText

    @Serializable @SerialName("NONE") data object None : CliText
}

/** `--locals` searches local declarations; without it the public default excludes them. */
@Serializable
internal enum class CliLocalDeclarations {
    INCLUDE
}

@Serializable
internal enum class CliNameMatch {
    EXACT,
    FUZZY,
}

@Serializable
internal enum class CliRetention {
    RETAIN
}

/**
 * The answer that a run accepts. A run that accepts only a complete answer refuses at once when it knows before its
 * read that the answer is partial. A run that accepts a partial answer reads and keeps its confirmed rows.
 */
@Serializable
internal enum class CliAcceptedCompleteness(val spelling: String) {
    COMPLETE("complete"),
    PARTIAL("partial"),
}

@Serializable
internal enum class CliKind(val spelling: String) {
    CLASS("class"),
    ENUM_ENTRY("enum-entry"),
    FUNCTION("function"),
    PROPERTY("property"),
    TYPE_ALIAS("type-alias"),
}

/** The kinds `--all` lists: the searchable kinds and constructors, which have no name of their own to search. */
@Serializable
internal enum class CliAllKind(val spelling: String) {
    CLASS("class"),
    CONSTRUCTOR("constructor"),
    ENUM_ENTRY("enum-entry"),
    FUNCTION("function"),
    PROPERTY("property"),
    TYPE_ALIAS("type-alias"),
}

@Serializable
internal enum class CliField(val spelling: String) {
    NAME("name"),
    LOCATION("location"),
    SIGNATURE("signature"),
    SOURCE("source"),
    KEY("key"),
}

@Serializable
internal enum class CliRelation(val spelling: String) {
    REFERENCES("references"),
    CALLERS("callers"),
    CALLEES("callees"),
    IMPLEMENTATIONS("implementations"),
    INHERITORS("inheritors"),
    OVERRIDES("overrides"),
    SUPERS("supers"),
    TYPE_USES("type-uses"),
}

@Serializable
internal enum class CliRegion(val spelling: String) {
    ANCHOR("anchor"),
    CALLABLE_BODY("callable-body"),
    CLASS_BODY("class-body"),
    FILE("file"),
    ENCLOSING_DECLARATION("enclosing-declaration"),
    ENCLOSING_CALLABLE_BODY("enclosing-callable-body"),
    ENCLOSING_CLASS_BODY("enclosing-class-body"),
}
