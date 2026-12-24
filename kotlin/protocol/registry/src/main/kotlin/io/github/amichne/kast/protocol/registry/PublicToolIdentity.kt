// Generated from tools.schema.json by packaging/internal/query/generate-public-query.py. Do not edit.
package io.github.amichne.kast.protocol.registry

import io.github.amichne.kast.protocol.contract.CanonicalOperation

const val PUBLIC_TOOL_CONTRACT_VERSION = 24

const val PUBLIC_TOOL_NAMESPACE_DESCRIPTION = "Compiler-grounded Kotlin source intelligence from Kast."

/** Closed presentation identities; canonical operations retain effect and budget ownership. */
enum class PublicToolIdentity(
    val toolName: String,
    val operation: CanonicalOperation,
    val description: String,
    val loading: HostedToolLoading,
) {
    QUERY_SYMBOLS("query_symbols", CanonicalOperation.QUERY_RUN,
        "Choose the operation before execution. QUERY is the pipeline envelope, not a separate analysis alg" +
            "orithm.\n\nSELECT: use SEARCH_DECLARATIONS, ALL_DECLARATIONS, AT_LOCATION or issued SYMBOL_REFS to" +
            " return declarations; no relationship expansion is implicit.\n\nRELATION/TRAVERSAL: EXPAND_RELATIO" +
            "N follows one compiler-confirmed relationship hop; WALK repeats one selected relation until no new" +
            " declaration remains, or to an explicit maximum_depth, and returns depth-bearing TRAVERSAL_RECORDS" +
            ". CALLERS follows incoming calls; CALLEES follows outgoing calls, including constructors.\n\nTRACE" +
            ": a fixed affected-use recipe over exact declarations: references, implementations or overrides, d" +
            "irect callers, and one further caller layer. It returns grouped SYMBOLS with proven connections an" +
            "d occurrences; it has no arbitrary depth control and does not follow runtime values.\n\nIMPACT: a " +
            "forward Kotlin value investigation from an exact producer invocation, requiring enclosing and call" +
            "able refs plus the whole invocation range. It returns VALUE_PATHS or IMPACT_WITNESS; model-assiste" +
            "d transfers and unresolved boundaries keep their qualifications. It is not a general declaration d" +
            "ependency walk.\n\nExpansion scope restricts destinations independently of discovery scope. None o" +
            "f these proves runtime behavior or unrestricted transitive reachability.\n\nREAD_RESULT and RESUME" +
            " only deliver produced evidence; READ_SOURCE reads source under an issued selector. Use simple exa" +
            "ct-name flags for discovery; use one JSON RUN request for WALK or IMPACT. Inspect only the needed " +
            "syntax after choosing the operation.\n\nEvery RUN uses the complete-only policy unless it sets acc" +
            "epted_completeness to PARTIAL. A complete-only RUN that is known to be partial before its read ref" +
            "uses at once. Its proof model is COMPILER_RESOLVED_STATIC_V1, or COMPILER_RESOLVED_DECLARED_EFFECT" +
            "S_V1 when the run applies a declared effect set. Preserve incomplete answers and recovery evidence" +
            ". Presentation limits do not reduce the semantic question. Copy issued references unchanged; inspe" +
            "ct overload signatures before exact selection.",
        HostedToolLoading.DEFERRED,
    ),
    CHECK_DIAGNOSTICS("check_diagnostics", CanonicalOperation.DIAGNOSTIC_CHECK,
        "Check compiler diagnostics for a file or recursively beneath a directory in the session workspace." +
            " Use '.' explicitly for the workspace root. This is not symbol search and does not build the proje" +
            "ct. Results retain incomplete-coverage evidence; an incomplete empty result does not establish tha" +
            "t the scope is clean. Requires the saved, indexed IntelliJ state.",
        HostedToolLoading.EAGER,
    ),
    ADD_DECLARATION("add_declaration", CanonicalOperation.CHANGE,
        "Add one declaration at an exact top-level Kotlin target. A class or object target inserts into its" +
            " existing body. A function, property, or type alias target inserts after that declaration. Kast pl" +
            "ans and applies the change, examines the resulting source, and reports a verified receipt or finit" +
            "e failure with recovery evidence. Preserve the returned result. A cancelled or missing response do" +
            "es not prove that no write occurred.",
        HostedToolLoading.DEFERRED,
    ),
    REPLACE_BODY("replace_body", CanonicalOperation.CHANGE,
        "Replace only the block body of one existing, non-inline named Kotlin function selected by an exact" +
            " Kast symbol reference. Kast plans, applies, verifies, and reports a verified receipt or finite fa" +
            "ilure with recovery evidence. The signature and surrounding source are preserved.",
        HostedToolLoading.DEFERRED,
    ),
}
