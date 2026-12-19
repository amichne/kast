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
            flagsFor(selected).joinToString(" ") { it.usage() } +
            "\n" +
            when (selected) {
                PublicCliCommandId.DECLARED_EFFECTS_CHECK,
                PublicCliCommandId.QUERY_SITES,
                PublicCliCommandId.QUERY_AFFECTED,
                PublicCliCommandId.QUERY_IMPACT,
                PublicCliCommandId.QUERY_CALLERS ->
                    publicCliDescription(selected, io.github.amichne.kast.protocol.registry.PublicToolCatalog.COMPLETE)
                else ->
                    selected
                        .toolIdentity()
                        .descriptionFor(io.github.amichne.kast.protocol.registry.PublicToolCatalog.COMPLETE)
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

private fun commandNotes(commands: List<PublicCliCommandId>): String =
    commands.singleOrNull()?.let(PublicCompositeCommand::of)?.notes ?: otherNotes(commands)

private fun otherNotes(commands: List<PublicCliCommandId>): String =
    when {
        commands.singleOrNull() == PublicCliCommandId.DIAGNOSTIC_CHECK ->
            "Select a file or directory with --path; use --path . explicitly for the workspace root.\n" +
                "Example: kast diagnostic check --path src/main/kotlin --max-diagnostics 100 --json\n" +
                "--request FILE or --request - accepts the packaged diagnostic input. Preserve incomplete coverage."
        commands.any { it == PublicCliCommandId.QUERY || it == PublicCliCommandId.QUERY_PLAN } ->
            "--request FILE reads JSON from a file; --request - reads JSON from stdin.\n" +
                "Supply a RUN action directly or a full public argument document.\n" +
                "Example: kast query --request - --json < query.json\n" +
                "--fields accepts unique values: ${CliField.entries.joinToString(",") { it.spelling }}; " +
                "use with --output symbols.\n" +
                "Bound presentation with --max-results and --max-returned-bytes; preserve qualifications.\n" +
                "Sources: --name, --ref, --file/--offset, --all (with --kind, --in, --source-set), " +
                "--library PACKAGE with --name, --from RESULT for a retained result, or --impact-seed SEED.\n" +
                "--impact-seed copies one producer_seed of a callers row unchanged; add --flow " +
                "kotlin-forward-v1 or kotlin-java-forward-v2, and --output value-paths --retain.\n" +
                "Pipeline stages apply in argv order: --relation, --visibility LIST, and set stages " +
                "--intersect, --union, --minus, --with (semi join), --without (anti join), each naming a " +
                "retained RESULT from --retain. --minus and --without prove absence only from " +
                "complete right coverage.\n" +
                "--relation-in DIR, --relation-source-set NAME, --relation-sources=production|test|all, and " +
                "--relation-generated=exclude|include restrict every --relation hop and trace before enumeration; " +
                "by default they span all imported source sets, with test and generated sources included.\n" +
                "--then=trace ends the query with a trace; without it, the query emits its rows.\n" +
                "Use --declared-effects for all declared effect sets or --declared-effects=ID,ID for reviewed IDs " +
                "without spaces.\n" +
                "A run accepts only a complete answer, and refuses at once when it is known to be partial before " +
                "its read. --accepted-completeness=partial runs the read and returns the confirmed rows on a " +
                "partial page, which exits 10 and never proves absence.\n" +
                "Use kast describe query --section examples --json for request documents."
        commands.any { it == PublicCliCommandId.RESULT_READ || it == PublicCliCommandId.RESULT_RESUME } ->
            "Use issued result references, both cursors, or an issued output continuation.\n" +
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
        commands.all { it.edits } -> editNotes(commands.first())
        commands.singleOrNull() == PublicCliCommandId.DESCRIBE ->
            "Use --section input or output with --pointer '' for the root, or a returned JSON Pointer.\n" +
                "Schema pages accept --cursor, --max-results 1..128, and --max-returned-bytes 1024..65536.\n" +
                "Omit --pointer to export the full section: kast describe query --section input --json > input-schema.json"
        else -> "Use an issued source reference. Bound source text with --max-returned-bytes."
    }

private fun PublicCliFlag.usage(): String =
    listOf(
            "[",
            spelling,
            when {
                takesValue -> " VALUE"
                inlineValue != null -> listOf("[", "=VALUE", "]").joinToString("")
                else -> ""
            },
            "]",
        )
        .joinToString("")

/** A controlled edit reads one request document and answers with its change receipt or its recovery evidence. */
private fun editNotes(command: PublicCliCommandId): String =
    "--request FILE reads the edit request from a file; --request - reads it from stdin.\n" +
        "Select the target with kast find or kast query, and copy its issued exact reference unchanged.\n" +
        "Example: kast edit replace-body --request - --json < edit.json\n" +
        "The answer is the change receipt, or a failure with its recovery evidence. A cancelled or missing " +
        "answer does not prove that no write occurred: inspect the source and the diff, and never replay " +
        "the request to find out.\n" +
        "Use kast describe ${command.id} --section examples --json for request documents."
