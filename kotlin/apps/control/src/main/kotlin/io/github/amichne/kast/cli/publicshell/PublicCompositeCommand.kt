package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.cli.mcp.McpStructuredResults
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** A command that composes several Kast reads into one report, with its purpose and its help notes. */
internal enum class PublicCompositeCommand(val id: PublicCliCommandId, val purpose: String, val notes: String) {
    SITES(
        PublicCliCommandId.QUERY_SITES,
        "List the reference sites of one declaration: every page of one retained references query, each " +
            "occurrence on its source line, and a completeness summary settled on all of its evidence. Imports, " +
            "labels and callable references only count; a comment line counts as a documentation link.",
        "Select the declaration with an issued exact --ref. The relation scope flags restrict the sites.\n" +
            "Example: kast query sites --ref REF --relation-production-only --json\n" +
            "--accounted adds each resolved position; --list-callable-references lists ::f as a site.\n" +
            "--omit-line-text lists each site without its line text.\n" +
            "A query reply that is not complete is printed unchanged with its exit status.\n" +
            "--accepted-completeness=partial lists the confirmed sites of an incomplete answer; " +
            "completeness.state is then partial and gaps names each reason. Absence is not proven.\n" +
            "A partial report exits 10.",
    ),
    AFFECTED(
        PublicCliCommandId.QUERY_AFFECTED,
        "List, for each declaration that the diff against a git base revision changes, the code that uses it " +
            "and that the diff does not edit, split into production and test files. A member that a changed " +
            "override overrides is listed too. Each list keeps its completeness; the report names every reason the " +
            "answer is not proven complete.",
        "Name the git revision to compare the working tree with in --base. The relation scope flags restrict " +
            "the uses.\n" +
            "Example: kast query affected --base origin/main --json\n" +
            "Each changed declaration lists its production and test uses outside the diff, with its completeness.\n" +
            "A list that is not proven complete names its gaps and reasons in completeness, " +
            "and the command exits 10.\n" +
            "--accepted-completeness=partial applies to the use lists: each lists its confirmed uses as partial. The " +
            "declaration listings, supers lists and removals stay complete-only. Absence is not proven.",
    ),
    IMPACT(
        PublicCliCommandId.QUERY_IMPACT,
        "Trace the value of one Kotlin call of a declaration: select a seeded callers row, run one retained " +
            "impact investigation from its producer seed, print its value paths, and count where each path of an " +
            "unproven run stops. " +
            "A declaration without a seeded call is refused with the reason Kast issued no seed for each call.",
        "Select the declaration with an issued exact --ref. --seed N traces the Nth callers row that carries a " +
            "seed; it defaults to 1.\n" +
            "Example: kast query impact --ref REF --flow kotlin-java-forward-v2 --json\n" +
            "The relation scope flags and --declared-effects apply only to the callers query, so they restrict the " +
            "seeds, not the flow; the run reads no declared effect.\n" +
            "A callers listing that Kast did not prove complete still supplies the seeds of its proven rows; " +
            "seed_listing.completeness names its gap.\n" +
            "value_paths prints at most 32 paths, each site as its file and UTF-16 range, each step with its edge, " +
            "and its stop; value_paths_left counts the rest.\n" +
            "A run that is not proven complete is partial in completeness, counts where its paths stop in frontiers, " +
            "and keeps its exit status.\n" +
            "--accepted-completeness=partial applies to the callers query and the run. A run that Kast cannot prove " +
            "complete then reports its confirmed paths with completeness.state partial and its gaps, and exits 10.",
    ),
    CALLERS(
        PublicCliCommandId.QUERY_CALLERS,
        "List the callers of one declaration, each with its calls on their source lines and why Kast names it the " +
            "caller. An answer that Kast cannot prove keeps the callers it proved, names why the rest is open, and " +
            "lists every source use in the same scope, so no recovery query is needed.",
        "Select the declaration with an issued exact --ref. The relation scope flags restrict the callers and the " +
            "source uses.\n" +
            "Example: kast query callers --ref REF --relation-production-only --json\n" +
            "--declared-effects applies the declared effect sets to the callers query; the source uses read no " +
            "declared effect.\n" +
            "An incomplete report names its gap in completeness and exits 10. A source use names where the call " +
            "text is, not who " +
            "runs it.\n" +
            "A callers query that is known to be partial before its read refuses at once. " +
            "--accepted-completeness=partial runs the read and keeps the callers it proved.",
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
                // A report, a refusal, or a reply of a query that the command cannot read.
                CALLERS ->
                    listOf(
                        generatedRequestSchema(CallersReport.Complete.serializer()),
                        generatedRequestSchema(CallersReport.Incomplete.serializer()),
                        generatedRequestSchema(CallersRefusal.serializer()),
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
