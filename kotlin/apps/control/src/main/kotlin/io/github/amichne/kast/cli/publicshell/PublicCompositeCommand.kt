package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.cli.mcp.McpStructuredResults
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** A command that composes several Kast reads into one report, with its help notes. */
internal enum class PublicCompositeCommand(val id: PublicCliCommandId, val notes: String) {
    SITES(
        PublicCliCommandId.QUERY_SITES,
        "Select the declaration with an issued exact --ref. The relation scope flags restrict the sites.\n" +
            "Example: kast query sites --ref REF --relation-production-only --json\n" +
            "--accounted adds each resolved position; --list-callable-references lists ::f as a site.\n" +
            "--omit-line-text lists each site without its line text.\n" +
            "A query reply that is not complete is printed unchanged with its exit status.",
    ),
    AFFECTED(
        PublicCliCommandId.QUERY_AFFECTED,
        "Name the git revision to compare the working tree with in --base. The relation scope flags restrict " +
            "the uses.\n" +
            "Example: kast query affected --base origin/main --json\n" +
            "Each changed declaration lists its production and test uses outside the diff, with its verdict.\n" +
            "A list that is not proven complete names its reason in incomplete, and the command exits 10.",
    ),
    IMPACT(
        PublicCliCommandId.QUERY_IMPACT,
        "Select the declaration with an issued exact --ref. --seed N traces the Nth callers row that carries a " +
            "seed; it defaults to 1.\n" +
            "Example: kast query impact --ref REF --flow kotlin-java-forward-v2 --json\n" +
            "The relation scope flags and --packs apply only to the callers query; the run reads no pack rule.\n" +
            "A run that is not proven complete counts where its paths stop in frontiers, and keeps its exit status.",
    );

    /** Its report, its refusal, and what else it passes through. */
    fun outputSchema(): JsonObject {
        val variants =
            when (this) {
                // A report, a refusal, or a query reply that was not complete, unchanged.
                SITES ->
                    listOf(
                        generatedRequestSchema(SitesReport.serializer()),
                        generatedRequestSchema(SitesRefusal.serializer()),
                        semanticReplySchema(McpStructuredResults.semanticSchemaFor(id.toolIdentity().toolName)),
                    )
                // A report or a refusal; a use list that a reply stopped carries that reply in its rejection.
                AFFECTED ->
                    listOf(
                        generatedRequestSchema(AffectedReport.serializer()),
                        generatedRequestSchema(AffectedRefusal.serializer()),
                    )
                // A report, a refusal, or a reply of the callers query or the run that the command cannot read.
                IMPACT ->
                    listOf(
                        generatedRequestSchema(ImpactTracedReport.serializer()),
                        generatedRequestSchema(ImpactQualifiedReport.serializer()),
                        generatedRequestSchema(ImpactSeedRefusal.serializer()),
                        generatedRequestSchema(ImpactRefusal.serializer()),
                        generatedRequestSchema(SitesRefusal.serializer()),
                        semanticReplySchema(McpStructuredResults.semanticSchemaFor(id.toolIdentity().toolName)),
                    )
            }
        return discoveryJson.encodeToJsonElement(SchemaUnion(variants)).jsonObject
    }

    companion object {
        fun of(id: PublicCliCommandId): PublicCompositeCommand? = entries.firstOrNull { it.id == id }
    }
}
