package io.github.amichne.kast.cli

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Independent public-input fixtures for CLI contract consumers. */
internal object PublicQueryInputFixture {
    private val json = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        explicitNulls = true
    }

    fun search(name: String, kinds: List<String>? = null, fields: List<String>? = null): String =
        encode(Source.Search(name, kinds = kinds), fields = fields)

    fun all(fields: List<String>? = null): String = encode(Source.All(), fields = fields)

    fun workConstraint(): String =
        json.encodeToString(ConstrainedQuery(ConstrainedRun(Source.All(), Emit(null), WorkBudget(1))))

    fun references(values: List<String>): String = encode(Source.References(values))

    fun unsupportedStep(): String = encode(Source.All(), steps = listOf(Step("check_diagnostics")))

    private fun encode(source: Source, steps: List<Step>? = null, fields: List<String>? = null): String =
        json.encodeToString(Query.serializer(), Query(Run(source, steps, Emit(fields?.let(::SymbolOutput)))))

    @Serializable private data class Query(val request: Run)

    @Serializable private data class ConstrainedQuery(val request: ConstrainedRun)

    @Serializable
    private data class ConstrainedRun(
        val source: Source,
        @SerialName("terminal_step") val terminalStep: Emit,
        @SerialName("execution_budget") val executionBudget: WorkBudget,
        val type: String = "RUN",
    )

    @Serializable private data class WorkBudget(@SerialName("max_work_units") val maxWorkUnits: Long)

    @Serializable
    private data class Run(
        val source: Source,
        val steps: List<Step>?,
        @SerialName("terminal_step") val terminalStep: Emit,
        val type: String = "RUN",
    )

    @Serializable private data class Emit(val output: SymbolOutput?, val type: String = "EMIT")

    @Serializable private data class SymbolOutput(val fields: List<String>, val type: String = "SYMBOLS")

    @Serializable private data class Step(val type: String)

    @Serializable
    private sealed interface Source {
        @Serializable
        @SerialName("SEARCH_DECLARATIONS")
        data class Search(
            @SerialName("declaration_name") val name: String,
            @SerialName("name_match") val matching: String? = null,
            @SerialName("declaration_kinds") val kinds: List<String>? = null,
            val scope: String? = null,
        ) : Source

        @Serializable
        @SerialName("ALL_DECLARATIONS")
        data class All(
            @SerialName("declaration_kinds") val kinds: List<String>? = null,
            val scope: String? = null,
        ) : Source

        @Serializable
        @SerialName("SYMBOL_REFS")
        data class References(@SerialName("symbol_refs") val values: List<String>) : Source
    }
}
