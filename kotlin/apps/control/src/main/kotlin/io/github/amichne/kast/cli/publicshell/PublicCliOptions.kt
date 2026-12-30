package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** Lexical options share their inventory with local discovery. Semantic limits stay in public admission. */
internal enum class PublicCliFlag(
    val spelling: String,
    val takesValue: Boolean = true,
    val repeated: Boolean = false,
    /** A bare flag, or one value given only as `--flag=VALUE`, so it never consumes the next word. */
    val inlineValue: PublicCliInlineValue? = null,
) {
    WORKSPACE("--workspace"),
    JSON("--json", false),
    JQ("--jq"),
    JQ_TIMEOUT("--jq-timeout-ms"),
    JQ_BYTES("--jq-max-bytes"),
    HELP("--help", false),
    REQUEST("--request"),
    /** An inspection profile that IntelliJ IDEA wrote, such as `.idea/inspectionProfiles/Team.xml`. */
    PROFILE("--profile"),
    /** The committed rule whose baseline has the waivers of a call replacement plan. */
    RULE("--rule"),
    /** A committed file with the calls that a rule accepts. */
    BASELINE("--baseline"),
    /** `json` (the default) or `sarif`: the form of the report of a rule. */
    FORMAT("--format"),
    /** `NAME=VALUE` for one parameter of the query file that `--request` reads. */
    BIND("--bind", repeated = true),
    NAME("--name"),
    REF("--ref", repeated = true),
    FILE("--file"),
    PATH("--path"),
    MAX_DIAGNOSTICS("--max-diagnostics"),
    OFFSET("--offset"),
    DIRECTORY("--in"),
    SOURCE_SET("--source-set", repeated = true),
    KIND("--kind", repeated = true),
    NAME_MATCH("--name-match"),
    LOCALS("--locals", false),
    LIBRARY("--library"),
    /** The value of a `key` field: one source declaration without a location. */
    KEY("--key"),
    RELATION("--relation", repeated = true),
    /** `--then=trace` ends the query with a trace; without it, the query emits its rows. */
    THEN("--then"),
    OUTPUT("--output"),
    FIELDS("--fields"),
    RETAIN("--retain", false),
    DECLARED_EFFECTS("--declared-effects", false, inlineValue = PublicCliInlineValue.COMMA_SEPARATED_SET_IDS),
    /** `complete` (the default) or `partial`: the answer that the run accepts. */
    ACCEPTED_COMPLETENESS("--accepted-completeness"),
    ALL("--all", false),
    FROM("--from"),
    /** An issued `producerSeed` of a callers occurrence row, copied unchanged and decoded as its contract type. */
    IMPACT_SEED("--impact-seed"),
    FLOW("--flow"),
    VISIBILITY("--visibility", repeated = true),
    ANNOTATION("--annotation", repeated = true),
    MODIFIER("--modifier", repeated = true),
    MODALITY("--modality", repeated = true),
    RECEIVER_TYPE("--receiver-type", repeated = true),
    PARAMETER_TYPE("--parameter-type", repeated = true),
    RETURN_TYPE("--return-type", repeated = true),
    PARAMETERS("--parameters", repeated = true),
    /** One part that the declaration has none of. */
    NONE("--none", repeated = true),
    /** The directory whose source does not call the function. */
    NOT_CALLED_IN("--not-called-in", repeated = true),
    INTERSECT("--intersect", repeated = true),
    UNION("--union", repeated = true),
    MINUS("--minus", repeated = true),
    WITH("--with", repeated = true),
    WITHOUT("--without", repeated = true),
    RELATION_IN("--relation-in"),
    RELATION_SOURCE_SET("--relation-source-set", repeated = true),
    /** `production`, `test` or `all`: the source roots that a relation destination may sit in. */
    RELATION_SOURCES("--relation-sources"),
    /** `exclude` or `include`: whether a relation destination may sit in generated sources. */
    RELATION_GENERATED("--relation-generated"),
    /** The identity of the edit that `edit restore` ends, from an edit answer or from `kast status`. */
    EDIT("--edit"),
    /** `edit restore` leaves this file as it is, although its content changed after the edit. */
    KEEP("--keep"),
    /** `edit restore` writes the original over the changed content of this file. */
    OVERWRITE("--overwrite"),
    /** `report sites` also reports each resolved position, so a text search can leave it out. */
    ACCOUNTED("--accounted", false),
    /** `report sites` lists a callable reference such as `::f` as a site instead of only counting it. */
    LIST_CALLABLE_REFERENCES("--list-callable-references", false),
    /** `report sites` lists each site without its line text. */
    OMIT_LINE_TEXT("--omit-line-text", false),
    /** `report affected` compares the working tree with this git revision. */
    BASE("--base"),
    /** `report impact` traces the seed of this seeded callers row, counted from 1. */
    SEED("--seed"),
    MAX_RESULTS("--max-results"),
    MAX_BYTES("--max-returned-bytes"),
    MAX_ELAPSED("--max-elapsed-ms"),
    VERBOSE("--verbose", false),
    CURSOR("--cursor"),
    EVIDENCE_CURSOR("--evidence-cursor"),
    DETAIL("--detail"),
    CONTINUATION("--continuation"),
    REGION("--region"),
    TEXT("--text"),
    SECTION("--section"),
    POINTER("--pointer");

    fun accepts(command: PublicCliCommandId): Boolean = this in flagsFor(command)
}

internal val processFlags = setOf(PublicCliFlag.WORKSPACE, PublicCliFlag.JSON, PublicCliFlag.HELP) + jqFlags
private val queryFlags =
    setOf(
        PublicCliFlag.REQUEST,
        PublicCliFlag.BIND,
        PublicCliFlag.NAME,
        PublicCliFlag.REF,
        PublicCliFlag.FILE,
        PublicCliFlag.OFFSET,
        PublicCliFlag.DIRECTORY,
        PublicCliFlag.SOURCE_SET,
        PublicCliFlag.KIND,
        PublicCliFlag.NAME_MATCH,
        PublicCliFlag.LOCALS,
        PublicCliFlag.LIBRARY,
        PublicCliFlag.KEY,
        PublicCliFlag.RELATION,
        PublicCliFlag.THEN,
        PublicCliFlag.ALL,
        PublicCliFlag.FROM,
        PublicCliFlag.IMPACT_SEED,
        PublicCliFlag.FLOW,
        PublicCliFlag.VISIBILITY,
        PublicCliFlag.ANNOTATION,
        PublicCliFlag.MODIFIER,
        PublicCliFlag.MODALITY,
        PublicCliFlag.RECEIVER_TYPE,
        PublicCliFlag.PARAMETER_TYPE,
        PublicCliFlag.RETURN_TYPE,
        PublicCliFlag.PARAMETERS,
        PublicCliFlag.NONE,
        PublicCliFlag.NOT_CALLED_IN,
        PublicCliFlag.INTERSECT,
        PublicCliFlag.UNION,
        PublicCliFlag.MINUS,
        PublicCliFlag.WITH,
        PublicCliFlag.WITHOUT,
        PublicCliFlag.RELATION_IN,
        PublicCliFlag.RELATION_SOURCE_SET,
        PublicCliFlag.RELATION_SOURCES,
        PublicCliFlag.RELATION_GENERATED,
        PublicCliFlag.OUTPUT,
        PublicCliFlag.FIELDS,
        PublicCliFlag.RETAIN,
        PublicCliFlag.DECLARED_EFFECTS,
        PublicCliFlag.ACCEPTED_COMPLETENESS,
        PublicCliFlag.MAX_RESULTS,
        PublicCliFlag.MAX_BYTES,
        PublicCliFlag.MAX_ELAPSED,
        PublicCliFlag.VERBOSE,
    )

private val diagnosticFlags =
    setOf(
        PublicCliFlag.REQUEST,
        PublicCliFlag.PATH,
        PublicCliFlag.MAX_DIAGNOSTICS,
        PublicCliFlag.CONTINUATION,
        PublicCliFlag.MAX_ELAPSED,
        PublicCliFlag.MAX_BYTES,
        PublicCliFlag.VERBOSE,
    )

/** `result read` takes one retained result, its cursors, an issued detail selector and the output to present. */
private val resultReadFlags =
    setOf(
        PublicCliFlag.REF,
        PublicCliFlag.CURSOR,
        PublicCliFlag.EVIDENCE_CURSOR,
        PublicCliFlag.DETAIL,
        PublicCliFlag.OUTPUT,
        PublicCliFlag.FIELDS,
        PublicCliFlag.MAX_RESULTS,
        PublicCliFlag.MAX_BYTES,
        PublicCliFlag.VERBOSE,
    )

/** `report sites` takes one reference, the relation scope, the accepted answer and the report selections. */
internal val sitesFlags =
    setOf(
        PublicCliFlag.REF,
        PublicCliFlag.ACCEPTED_COMPLETENESS,
        PublicCliFlag.RELATION_IN,
        PublicCliFlag.RELATION_SOURCE_SET,
        PublicCliFlag.RELATION_SOURCES,
        PublicCliFlag.RELATION_GENERATED,
        PublicCliFlag.ACCOUNTED,
        PublicCliFlag.LIST_CALLABLE_REFERENCES,
        PublicCliFlag.OMIT_LINE_TEXT,
    )

/** `report affected` takes the base revision, and the relation scope and accepted answer of every use list. */
internal val affectedFlags =
    setOf(
        PublicCliFlag.BASE,
        PublicCliFlag.ACCEPTED_COMPLETENESS,
        PublicCliFlag.RELATION_IN,
        PublicCliFlag.RELATION_SOURCE_SET,
        PublicCliFlag.RELATION_SOURCES,
        PublicCliFlag.RELATION_GENERATED,
    )

/**
 * `report impact` takes one reference, the seed and flow of its run, the relation scope and declared effect sets of its
 * callers, and the answer that its callers query and its run accept.
 */
internal val impactFlags =
    setOf(
        PublicCliFlag.REF,
        PublicCliFlag.ACCEPTED_COMPLETENESS,
        PublicCliFlag.SEED,
        PublicCliFlag.FLOW,
        PublicCliFlag.RELATION_IN,
        PublicCliFlag.RELATION_SOURCE_SET,
        PublicCliFlag.RELATION_SOURCES,
        PublicCliFlag.RELATION_GENERATED,
        PublicCliFlag.DECLARED_EFFECTS,
    )

/**
 * `report callers` takes one reference, and the relation scope, declared effect sets and accepted answer of its callers
 * query.
 */
internal val callersFlags =
    setOf(
        PublicCliFlag.REF,
        PublicCliFlag.ACCEPTED_COMPLETENESS,
        PublicCliFlag.RELATION_IN,
        PublicCliFlag.RELATION_SOURCE_SET,
        PublicCliFlag.RELATION_SOURCES,
        PublicCliFlag.RELATION_GENERATED,
        PublicCliFlag.DECLARED_EFFECTS,
    )

internal fun flagsFor(command: PublicCliCommandId): Set<PublicCliFlag> =
    when (command) {
        PublicCliCommandId.QUERY,
        PublicCliCommandId.QUERY_PLAN -> processFlags + queryFlags
        PublicCliCommandId.RESULT_READ -> processFlags + resultReadFlags
        PublicCliCommandId.SOURCE_READ ->
            processFlags +
                setOf(
                    PublicCliFlag.REF,
                    PublicCliFlag.REGION,
                    PublicCliFlag.TEXT,
                    PublicCliFlag.MAX_BYTES,
                    PublicCliFlag.VERBOSE,
                )
        PublicCliCommandId.DIAGNOSTIC_CHECK -> processFlags + diagnosticFlags
        PublicCliCommandId.DECLARED_EFFECTS_CHECK,
        PublicCliCommandId.RULE_BASELINE -> processFlags
        PublicCliCommandId.RULE_CHECK -> processFlags + PublicCliFlag.BASELINE + PublicCliFlag.FORMAT
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY -> processFlags + PublicCliFlag.REQUEST
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT ->
            processFlags + setOf(PublicCliFlag.REQUEST, PublicCliFlag.RULE, PublicCliFlag.BASELINE)
        PublicCliCommandId.EDIT_RESTORE ->
            processFlags + setOf(PublicCliFlag.EDIT, PublicCliFlag.KEEP, PublicCliFlag.OVERWRITE)
        PublicCliCommandId.INSPECTION_RUN,
        PublicCliCommandId.EDIT_CLEANUP -> processFlags + setOf(PublicCliFlag.PATH, PublicCliFlag.PROFILE)
        PublicCliCommandId.DESCRIBE ->
            jqFlags +
                setOf(
                    PublicCliFlag.JSON,
                    PublicCliFlag.HELP,
                    PublicCliFlag.SECTION,
                    PublicCliFlag.POINTER,
                    PublicCliFlag.CURSOR,
                    PublicCliFlag.MAX_RESULTS,
                    PublicCliFlag.MAX_BYTES,
                )
    }

/** [sequence] keeps argv order across distinct flags; pipeline stages lower in exactly that order. */
internal data class LexicalArguments(
    val words: List<String>,
    val options: Map<PublicCliFlag, List<String>>,
    val sequence: List<Pair<PublicCliFlag, String>> = emptyList(),
) {
    operator fun get(flag: PublicCliFlag): String? = options[flag]?.singleOrNull()

    fun has(flag: PublicCliFlag): Boolean = flag in options

    fun values(flag: PublicCliFlag): List<String> = options[flag].orEmpty()
}

/** This lexer only recognizes argv. PublicToolContract remains the sole semantic admission owner. */
internal fun lexPublicCliArguments(argv: List<String>): Refinement<LexicalArguments, PublicCliArgumentFailure> {
    val words = mutableListOf<String>()
    val options = mutableMapOf<PublicCliFlag, MutableList<String>>()
    val sequence = mutableListOf<Pair<PublicCliFlag, String>>()
    var index = 0
    while (index < argv.size) {
        val token = argv[index]
        if (!token.startsWith("-")) {
            words.add(token)
            index++
            continue
        }
        val option =
            when (val parsed = lexOption(argv, index, options.keys)) {
                is Refinement.Rejected -> return parsed
                is Refinement.Refined -> parsed.value
            }
        options.getOrPut(option.flag) { mutableListOf() }.add(option.value)
        sequence.add(option.flag to option.value)
        index += option.width
    }
    return Refinement.Refined(LexicalArguments(words, options, sequence))
}

private data class LexicalOption(val flag: PublicCliFlag, val value: String, val width: Int)

private fun lexOption(
    argv: List<String>,
    index: Int,
    supplied: Set<PublicCliFlag>,
): Refinement<LexicalOption, PublicCliArgumentFailure> {
    val token = argv[index]
    val name = token.substringBefore('=')
    val flag =
        PublicCliFlag.entries.singleOrNull { it.spelling == name || name == "-h" && it == PublicCliFlag.HELP }
            ?: return Refinement.Rejected(PublicCliArgumentFailure.UnknownOption(PublicCliOptionSpelling.of(name)))
    if (!flag.repeated && flag in supplied) return flag.rejected(PublicCliFlagProblem.DUPLICATE_OPTION)
    if (flag.takesValue) return lexValue(argv, index, flag)
    if ('=' !in token) return Refinement.Refined(LexicalOption(flag, "", 1))
    val inline = token.substringAfter('=')
    if (flag.inlineValue == null || inline.isEmpty()) return flag.invalidValue()
    return Refinement.Refined(LexicalOption(flag, inline, 1))
}

private fun lexValue(
    argv: List<String>,
    index: Int,
    flag: PublicCliFlag,
): Refinement<LexicalOption, PublicCliArgumentFailure> {
    val token = argv[index]
    if ('=' in token) return Refinement.Refined(LexicalOption(flag, token.substringAfter('='), 1))
    val value = argv.getOrNull(index + 1)
    if (value == null || value.startsWith("--")) return flag.missingValue()
    return Refinement.Refined(LexicalOption(flag, value, 2))
}
