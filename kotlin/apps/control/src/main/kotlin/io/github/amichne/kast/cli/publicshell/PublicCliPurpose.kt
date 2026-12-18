package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity

/** Purpose is available in inventory and help without schema navigation or a semantic session. */
internal fun publicCliDescription(command: PublicCliCommandId, catalog: PublicToolCatalog): String =
    when (command) {
        PublicCliCommandId.QUERY -> PublicToolIdentity.QUERY_SYMBOLS.descriptionFor(catalog)
        PublicCliCommandId.QUERY_PLAN ->
            "Inspect request shape without workspace preparation or semantic execution. " +
                PublicToolIdentity.QUERY_SYMBOLS.descriptionFor(catalog)
        PublicCliCommandId.RESULT_READ ->
            "Present one page of retained evidence without semantic replay. Preserve the original output kind, " +
                "result reference, row and evidence cursors, completeness and qualifications. " +
                "Canonical detail reads also require the original output kind."
        PublicCliCommandId.RESULT_RESUME ->
            "Deliver produced output using an issued query-output continuation; no new semantic execution. " +
                "A retained-result cursor belongs to result read, not result resume."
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
        PublicCliCommandId.QUERY_SITES -> PublicCompositeCommand.SITES.purpose
        PublicCliCommandId.QUERY_AFFECTED -> PublicCompositeCommand.AFFECTED.purpose
        PublicCliCommandId.QUERY_IMPACT -> PublicCompositeCommand.IMPACT.purpose
        PublicCliCommandId.QUERY_CALLERS -> PublicCompositeCommand.CALLERS.purpose
        PublicCliCommandId.EDIT_ADD_DECLARATION -> PublicToolIdentity.ADD_DECLARATION.descriptionFor(catalog)
        PublicCliCommandId.EDIT_REPLACE_BODY -> PublicToolIdentity.REPLACE_BODY.descriptionFor(catalog)
        PublicCliCommandId.DESCRIBE ->
            "Read the installed command purposes, schemas and examples offline. No workspace preparation " +
                "or semantic execution. Choose the operation from its purpose before inspecting its syntax."
    }
