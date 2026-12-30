package io.github.amichne.kast.cli.publicshell

internal fun publicCliHelp(command: PublicCliCommandId?): String =
    if (command == null) {
        "Kast: compiler-grounded Kotlin queries.\n" +
            PublicCliCommandId.entries.joinToString("\n") { "  kast ${it.argv.joinToString(" ")}" } +
            "\nUse kast COMMAND --help for flags, or kast describe COMMAND for the contract summary.\n" +
            "Semantic commands emit one JSON document; diagnostics use stderr."
    } else publicCliHelp(listOf(command))

internal fun publicCliHelp(commands: List<PublicCliCommandId>): String =
    commands.joinToString("\n\n") { selected ->
        "kast ${selected.argv.joinToString(" ")} " +
            operand(selected) +
            flagsFor(selected).joinToString(" ") { it.optionalUsage() } +
            "\n" +
            when (selected) {
                PublicCliCommandId.DECLARED_EFFECTS_CHECK,
                PublicCliCommandId.RULE_CHECK,
                PublicCliCommandId.RULE_BASELINE,
                PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT,
                PublicCliCommandId.EDIT_RESTORE,
                PublicCliCommandId.INSPECTION_RUN,
                PublicCliCommandId.EDIT_CLEANUP -> publicCliDescription(selected)
                PublicCliCommandId.QUERY,
                PublicCliCommandId.QUERY_PLAN,
                PublicCliCommandId.RESULT_READ,
                PublicCliCommandId.SOURCE_READ,
                PublicCliCommandId.DIAGNOSTIC_CHECK,
                PublicCliCommandId.EDIT_ADD_DECLARATION,
                PublicCliCommandId.EDIT_REPLACE_BODY,
                PublicCliCommandId.DESCRIBE -> selected.toolIdentity().description
            } +
            "\nContract: kast describe ${selected.id}" +
            "\nSchema page: kast describe ${selected.id} --section input --pointer '' --json"
    } +
        "\nUse --json for JSON stdout. Progress and diagnostics use stderr.\n" +
        "--jq FILTER uses bundled jackson-jq $embeddedJqVersion on complete, partial and rejected answers; " +
        "the exit status keeps the completeness. Return exactly one JSON value; collect generators with [FILTER].\n" +
        "No external jq is needed. --jq-timeout-ms defaults to 5000 (1..60000); " +
        "--jq-max-bytes defaults to 16777216 (1..67108864). Limits are independent of semantic work.\n" +
        "Embedded jq supports navigation, map, select and composition; see describe for numeric and builtin limits.\n" +
        "Schema pages default to 16 entries and 16384 bytes. Follow pointers and next_cursor for more.\n" +
        commandNotes(commands)

private fun operand(command: PublicCliCommandId): String =
    if (command == PublicCliCommandId.RULE_CHECK || command == PublicCliCommandId.RULE_BASELINE) "FILE " else ""

private const val DIAGNOSTIC_NOTES =
    "Select a file or directory with --path; use --path . explicitly for the workspace root.\n" +
        "Example: kast diagnostic check --path src/main/kotlin --max-diagnostics 100 --json\n" +
        "Reads Kotlin files only. Java files are not checked, and a path without a Kotlin file is rejected.\n" +
        "--request FILE or --request - accepts the packaged diagnostic input. Preserve incomplete coverage."

private fun queryNotes(): String =
    "--request FILE reads JSON from a file; --request - reads JSON from stdin.\n" +
        "Supply a RUN action directly or a full public argument document.\n" +
        "Example: kast query --request - --json < query.json\n" +
        "A query file has type QUERY_FILE, a RUN request and typed parameters; " +
        "--bind NAME=VALUE gives each parameter its value.\n" +
        "--fields accepts unique values: ${CliField.entries.joinToString(",") { it.spelling }}; " +
        "use with --output symbols.\n" +
        "Bound presentation with --max-results and --max-returned-bytes; preserve qualifications.\n" +
        "Sources: --name, --ref, --file/--offset, --all (with --kind, --in, --source-set), " +
        "--key KEY from --fields key (with --in, --source-set), --library PACKAGE with --name, " +
        "--from RESULT for a retained result, or --impact-seed SEED.\n" +
        "--impact-seed copies one producer_seed of a callers row unchanged; add --flow " +
        "kotlin-forward-v1 or kotlin-java-forward-v2, and --output value-paths --retain.\n" +
        "Pipeline stages apply in argv order: --relation, --visibility LIST, --modifier LIST, " +
        "--modality LIST, --annotation CLASS, --receiver-type CLASS, --parameter-type CLASS, " +
        "--return-type CLASS, --parameters '(TYPE, ...)', --none PART, --not-called-in DIR, and set stages " +
        "--intersect, --union, --minus, --with (semi join), --without (anti join), each naming a " +
        "retained RESULT from --retain. --minus and --without prove absence only from " +
        "complete right coverage.\n" +
        "A filter keeps a row with one of its values; repeat it to require more. --modality is the result " +
        "after compiler plugins, and --modifier is the written keyword. --parameters compares the whole " +
        "parameter list, such as '(kotlin.String, kotlin.Int?)' or '<T : kotlin.Number>(T)', and '<>(...)' " +
        "has no type parameter; --fields=facts prints the list of each row. --none keeps a row without any " +
        "annotation, modifier, receiver or context parameter. --not-called-in DIR keeps the functions that no source " +
        "below DIR calls; a callable reference such as ::save is not a call.\n" +
        "--relation-in DIR, --relation-source-set NAME, --relation-sources=production|test|all, and " +
        "--relation-generated=exclude|include restrict every --relation hop and trace before enumeration; " +
        "with any of them, test and generated sources are included unless a flag excludes them.\n" +
        "With none of them, a hop searches every imported source set and follows the starting declaration on " +
        "generated sources, which a search excludes.\n" +
        "--then=trace ends the query with a trace; without it, the query emits its rows.\n" +
        "Use --declared-effects for all declared effect sets or --declared-effects=ID,ID for reviewed IDs " +
        "without spaces.\n" +
        "A run accepts only a complete answer, and refuses at once when it is known to be partial before " +
        "its read. --accepted-completeness=partial runs the read and returns the confirmed rows on a " +
        "partial page, which exits 10 and never proves absence.\n" +
        "Use kast describe query --section examples --json for request documents."

private fun commandNotes(commands: List<PublicCliCommandId>): String =
    when {
        commands.singleOrNull() == PublicCliCommandId.DIAGNOSTIC_CHECK -> DIAGNOSTIC_NOTES
        commands.any { it == PublicCliCommandId.QUERY || it == PublicCliCommandId.QUERY_PLAN } -> queryNotes()
        commands.singleOrNull() == PublicCliCommandId.RESULT_READ ->
            "Use an issued result reference and both cursors.\n" +
                "One command reads one bounded page; it does not drain later pages or rerun the query."
        commands.singleOrNull() == PublicCliCommandId.DECLARED_EFFECTS_CHECK ->
            "Reads kast-declared-effects.json at the workspace root and every declared effect set it declares. " +
                "No --declared-effects selection applies.\n" +
                "Example: kast declared-effects check --json\n" +
                "Read both workspace file schemas offline with " +
                "kast describe declared-effects.check --section examples --json.\n" +
                "Query the call inside the lambda before and after selecting the reviewed declared effect set.\n" +
                "kast query --name target --relation callers --json\n" +
                "kast query --name target --relation callers --declared-effects=acme-steps --json\n" +
                "Check .document.question.proof_model and .document.items[].connections[].attribution."
        commands.singleOrNull() == PublicCliCommandId.RULE_CHECK ->
            "FILE holds one rule. A relative path resolves against the current directory.\n" +
                "Example: kast rule check rules/no-direct-refund.json --json\n" +
                "Exit 12 means that the rule is violated, 0 that no violation exists in the scope, and 10 that Kast " +
                "cannot say so. A rejected file or an unknown declaration exits 2 and has no result.\n" +
                "--baseline FILE accepts the calls that a baseline lists by declaration key and number of calls. " +
                "More calls or fewer calls in a declaration than its entry says violate the rule. Print the first " +
                "baseline with kast rule baseline.\n" +
                "--format sarif prints SARIF 2.1.0 for code scanning, with the same exit status. A check that Kast " +
                "cannot run prints its refusal and no SARIF.\n" +
                "The rule covers direct calls of the exact declaration. A call through an override or an interface " +
                "names another declaration, and a callable reference is listed apart."
        commands.singleOrNull() == PublicCliCommandId.RULE_BASELINE ->
            "FILE holds one rule. A relative path resolves against the current directory.\n" +
                "Example: kast rule baseline rules/no-direct-refund.json --json > " +
                "rules/no-direct-refund.baseline.json\n" +
                "Then run kast rule check FILE --baseline BASELINE.\n" +
                "Exit 10 means that Kast refused, and the output is then not a baseline. Read reasons."
        commands.all { it.takesOnlyRequest } ->
            commands.joinToString("\n") { if (it.edits) editNotes(it) else CALL_REPLACEMENT_NOTES }
        commands.singleOrNull() == PublicCliCommandId.EDIT_RESTORE -> EDIT_RESTORE_NOTES
        commands.singleOrNull() == PublicCliCommandId.INSPECTION_RUN -> INSPECTION_RUN_NOTES
        commands.singleOrNull() == PublicCliCommandId.EDIT_CLEANUP -> EDIT_CLEANUP_NOTES
        // `kast edit --help`: each edit command, so each note.
        commands.all { it in PublicCliNamespace.EDIT.commands } ->
            commands.joinToString("\n") { commandNotes(listOf(it)) }
        commands.singleOrNull() == PublicCliCommandId.DESCRIBE ->
            "Use --section input or output with --pointer '' for the root, or a returned JSON Pointer.\n" +
                "Schema pages accept --cursor, --max-results 1..128, and --max-returned-bytes 1024..65536.\n" +
                "Omit --pointer to export the full section: kast describe query --section input --json > input-schema.json"
        else -> "Use an issued source reference. Bound source text with --max-returned-bytes."
    }

private const val CALL_REPLACEMENT_NOTES =
    "--request FILE reads the recipe from a file; --request - reads it from stdin.\n" +
        "Name each declaration by its key: kast query --name NAME --fields key --json\n" +
        "Example: kast edit plan-call-replacement --request recipe.json --json\n" +
        "--rule RULE --baseline BASELINE keeps each call that kast rule check reports as waived with these files.\n" +
        "The answer is complete also when calls stay, and .document.plan.reasons counts them. " +
        "Without proof of each use, Kast gives no plan.\n" +
        "Use kast describe edit.plan-call-replacement --section examples --json for a recipe."

private const val EDIT_RESTORE_NOTES =
    "Use it when an edit answer has \"source\": \"UNCONFIRMED\", or when kast status shows an unfinished edit.\n" +
        "Example: kast edit restore --json\n" +
        "Without --edit, Kast takes the one unfinished edit of the workspace. " +
        "Kast writes the original when the file holds the text of the edit, a part of a text or nothing.\n" +
        "When the file holds other content, Kast writes nothing, exits 10 and prints the original and the next " +
        "commands: --keep FILE leaves the content, and --overwrite FILE replaces it with the original.\n" +
        "A relative FILE resolves against the current directory. A second run of the same command is safe."

private const val INSPECTION_SELECTION_NOTES =
    "--path is a file or a directory below the workspace root; use --path . for the whole workspace.\n" +
        "--profile is a profile that IntelliJ IDEA wrote. A relative path resolves against the current directory. " +
        "An inspection that the profile does not name has its default state in the installed IDE.\n"

private const val INSPECTION_RUN_NOTES =
    INSPECTION_SELECTION_NOTES +
        "Example: kast inspection run --path src/main/kotlin --profile .idea/inspectionProfiles/Team.xml --json\n" +
        "Exit 0 means that each enabled inspection read each file, also when it has findings: read " +
        ".document.result.findings. Exit 10 means that .document.result.gaps names what Kast did not read."

private const val EDIT_CLEANUP_NOTES =
    INSPECTION_SELECTION_NOTES +
        "Example: kast edit cleanup --path src/main/kotlin --profile .idea/inspectionProfiles/Team.xml --json\n" +
        "Only an inspection that IntelliJ marks for Code Cleanup edits a file. .document.result.applied lists the " +
        "edits, and .document.result.remaining lists each finding that stays with its reason.\n" +
        "When a file changes while Kast inspects it, Kast writes no file and exits 10. Run the command again.\n" +
        "Kast compiles each changed file, but not the files that use it: run kast diagnostic check --path . or the " +
        "build after a cleanup."

/** A controlled edit reads one request document and answers with its change receipt or its recovery evidence. */
private fun editNotes(command: PublicCliCommandId): String =
    "--request FILE reads the edit request from a file; --request - reads it from stdin.\n" +
        "Select the target with kast find or kast query, and copy its issued exact reference unchanged.\n" +
        "Example: kast ${command.argv.joinToString(" ")} --request - --json < edit.json\n" +
        "The answer is the change receipt, or a failure with its recovery evidence. A cancelled or missing " +
        "answer does not prove that no write occurred: inspect the source and the diff, and never replay " +
        "the request to find out.\n" +
        "Use kast describe ${command.id} --section examples --json for request documents."
