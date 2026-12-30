package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.registry.PublicToolIdentity

/** Purpose is available in inventory and help without schema navigation or a semantic session. */
internal fun publicCliDescription(command: PublicCliCommandId): String =
    when (command) {
        PublicCliCommandId.QUERY -> PublicToolIdentity.QUERY_SYMBOLS.description
        PublicCliCommandId.QUERY_PLAN ->
            "Inspect request shape without workspace preparation or semantic execution. " +
                PublicToolIdentity.QUERY_SYMBOLS.description
        PublicCliCommandId.RESULT_READ ->
            "Present one page of retained evidence without semantic replay. Preserve the original output kind, " +
                "result reference, row and evidence cursors, completeness and qualifications. " +
                "Canonical detail reads also require the original output kind."
        PublicCliCommandId.SOURCE_READ ->
            "Read a source region under an issued exact or occurrence selector. This does not expand " +
                "relationships or investigate value flow. Stale selectors reject."
        PublicCliCommandId.DIAGNOSTIC_CHECK ->
            "Read compiler diagnostics for one workspace-relative file or directory; preserve coverage and " +
                "incomplete answers. This does not perform a declaration traversal, trace or impact investigation."
        PublicCliCommandId.DECLARED_EFFECTS_CHECK ->
            "List each declared effect set the workspace manifest declares, with each rule's binding on the " +
                "current read. Runs no query and applies no rule; a set or rule that a --declared-effects run " +
                "would reject makes the answer partial. The examples section contains the two workspace file schemas."
        PublicCliCommandId.RULE_CHECK ->
            "Decide one committed rule on the current source. The result is VIOLATED with the location of each " +
                "violation (exit 12), PROVEN_ABSENT (exit 0) or NOT_PROVEN with the gaps (exit 10). The input " +
                "section contains the schema of the rule file."
        PublicCliCommandId.RULE_BASELINE ->
            "Print a baseline file that accepts each direct call that a committed rule finds on the current source, " +
                "with the declaration key of each caller and its number of calls. Kast refuses (exit 10) when its " +
                "read is partial or a check with the baseline could not pass. Writes no file."
        PublicCliCommandId.EDIT_ADD_DECLARATION -> PublicToolIdentity.ADD_DECLARATION.description
        PublicCliCommandId.EDIT_REPLACE_BODY -> PublicToolIdentity.REPLACE_BODY.description
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT ->
            "Show what one recipe does to each use of a top-level Kotlin function, as a dry run that writes no file. " +
                "The compiler reads each changed file in memory. The answer is a partition: each use has a new text, " +
                "or a reason that it stays."
        PublicCliCommandId.EDIT_RESTORE ->
            "End an edit that stopped before Kast could confirm it. The file gets the content from before the edit, " +
                "also after a stop of the IDE process. Kast never overwrites content that it does not know, " +
                "unless --overwrite names the file."
        PublicCliCommandId.INSPECTION_RUN ->
            "Run the inspections that an IntelliJ inspection profile enables on the Kotlin files of one path. " +
                "Writes no file. Each finding says whether kast edit cleanup can apply its edit. The answer is " +
                "partial when an inspection or a file was not read, and it names each one."
        PublicCliCommandId.EDIT_CLEANUP ->
            "Apply the edits of the cleanup inspections that an IntelliJ inspection profile enables on the Kotlin " +
                "files of one path. Kast writes only edits after which the file still compiles, and only while each " +
                "file has the content that it inspected. The answer lists the applied edits and each finding that stays."
        PublicCliCommandId.DESCRIBE ->
            "Read the installed command purposes, schemas and examples offline. No workspace preparation " +
                "or semantic execution. Choose the operation from its purpose before inspecting its syntax."
    }
