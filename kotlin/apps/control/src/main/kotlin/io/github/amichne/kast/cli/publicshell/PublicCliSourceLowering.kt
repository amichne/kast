package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// Source selection for flag ingress: exactly one source, and each source rejects the scopes it cannot use.
internal fun parseSource(arguments: LexicalArguments): Refinement<CliSource, PublicCliArgumentFailure> {
    val name = arguments[PublicCliFlag.NAME]
    if (selectedSources(arguments) != 1) return Refinement.Rejected(PublicCliArgumentFailure.INVALID_SOURCE)
    if (arguments.has(PublicCliFlag.FLOW) && !arguments.has(PublicCliFlag.IMPACT_SEED))
        return Refinement.Rejected(PublicCliArgumentFailure.IRRELEVANT_OPTION)
    val library = arguments[PublicCliFlag.LIBRARY]
    if (library != null) return parseLibrarySource(arguments, name, library)
    if (name != null) return parseSearchSource(arguments, name)
    if (arguments.has(PublicCliFlag.ALL)) return parseAllSource(arguments)
    if (sourceScopeFlags.any(arguments::has)) return Refinement.Rejected(PublicCliArgumentFailure.IRRELEVANT_OPTION)
    return parseIdentitySource(arguments)
}

/** Only declaration searches and enumerations take a source scope; every other source rejects one. */
private val sourceScopeFlags =
    setOf(
        PublicCliFlag.DIRECTORY,
        PublicCliFlag.SOURCE_SET,
        PublicCliFlag.KIND,
        PublicCliFlag.NAME_MATCH,
        PublicCliFlag.LOCALS,
    )

/** Exactly one source selection is valid; `--file` and `--offset` together select one location. */
private fun selectedSources(arguments: LexicalArguments): Int =
    listOf(
            arguments.has(PublicCliFlag.NAME),
            arguments.has(PublicCliFlag.REF),
            arguments.has(PublicCliFlag.FILE) || arguments.has(PublicCliFlag.OFFSET),
            arguments.has(PublicCliFlag.ALL),
            arguments.has(PublicCliFlag.FROM),
            arguments.has(PublicCliFlag.IMPACT_SEED),
        )
        .count { it }

/** A source named by issued identities: a retained result, references, a location or an impact seed. */
private fun parseIdentitySource(arguments: LexicalArguments): Refinement<CliSource, PublicCliArgumentFailure> {
    val seed = arguments[PublicCliFlag.IMPACT_SEED]
    val retained = arguments[PublicCliFlag.FROM]
    val refs = arguments.values(PublicCliFlag.REF)
    val file = arguments[PublicCliFlag.FILE]
    val offset = arguments[PublicCliFlag.OFFSET]
    return when {
        seed != null -> parseImpactSource(seed, arguments[PublicCliFlag.FLOW])
        retained != null -> Refinement.Refined(CliSource.Result(retained))
        refs.isNotEmpty() -> Refinement.Refined(CliSource.References(refs))
        file != null && offset != null -> Refinement.Refined(CliSource.Location(file, offset.toLong()))
        else -> Refinement.Rejected(PublicCliArgumentFailure.INVALID_SOURCE)
    }
}

/**
 * An impact run starts from one issued producer seed. The seed decodes as its contract type here, so a malformed seed
 * rejects before admission; admission still owns its identity and authority. Without `--flow` the contract default
 * applies.
 */
private fun parseImpactSource(seed: String, flow: String?): Refinement<CliSource, PublicCliArgumentFailure> {
    val producer =
        try {
            Json.decodeFromString(QueryImpactProducerDocument.serializer(), seed)
        } catch (_: SerializationException) {
            return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
        } catch (_: IllegalArgumentException) {
            return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
        }
    if (flow == null) return Refinement.Refined(CliSource.Impact(listOf(producer)))
    return when (val selected = parseImpactFlow(flow)) {
        is Refinement.Rejected -> selected
        is Refinement.Refined -> Refinement.Refined(CliSource.Impact(listOf(producer), flow = selected.value))
    }
}

/** A flow in its CLI spelling: the contract name in lower case, with `-` for `_`. */
internal fun parseImpactFlow(raw: String): Refinement<QueryImpactFlowDocument, PublicCliArgumentFailure> =
    QueryImpactFlowDocument.entries
        .singleOrNull { it.name.lowercase().replace('_', '-') == raw }
        ?.let { Refinement.Refined(it) } ?: Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)

/** A library search needs an exact name, and it rejects source scopes instead of ignoring them. */
private fun parseLibrarySource(
    arguments: LexicalArguments,
    name: String?,
    library: String,
): Refinement<CliSource, PublicCliArgumentFailure> {
    if (name == null || sourceScopeFlags.any(arguments::has))
        return Refinement.Rejected(PublicCliArgumentFailure.IRRELEVANT_OPTION)
    return Refinement.Refined(CliSource.Library(name, library))
}

private fun parseSearchSource(
    arguments: LexicalArguments,
    name: String,
): Refinement<CliSource, PublicCliArgumentFailure> {
    val match =
        when (arguments[PublicCliFlag.NAME_MATCH]) {
            null -> null
            "exact" -> CliNameMatch.EXACT
            "fuzzy" -> CliNameMatch.FUZZY
            else -> return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
        }
    val kinds =
        parseKinds(arguments, CliKind.entries, CliKind::spelling)
            ?: return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
    return Refinement.Refined(
        CliSource.Search(
            name,
            match,
            if (arguments.has(PublicCliFlag.LOCALS)) CliLocalDeclarations.INCLUDE else null,
            kinds.takeIf { it.isNotEmpty() },
            directoryScope(arguments),
        )
    )
}

private fun parseAllSource(arguments: LexicalArguments): Refinement<CliSource, PublicCliArgumentFailure> {
    if (arguments.has(PublicCliFlag.NAME_MATCH) || arguments.has(PublicCliFlag.LOCALS))
        return Refinement.Rejected(PublicCliArgumentFailure.IRRELEVANT_OPTION)
    val kinds =
        parseKinds(arguments, CliAllKind.entries, CliAllKind::spelling)
            ?: return Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
    return Refinement.Refined(CliSource.All(kinds.takeIf { it.isNotEmpty() }, directoryScope(arguments)))
}

private fun <K> parseKinds(arguments: LexicalArguments, kinds: List<K>, spelling: (K) -> String): List<K>? =
    arguments.values(PublicCliFlag.KIND).map { raw -> kinds.singleOrNull { spelling(it) == raw } ?: return null }

private fun directoryScope(arguments: LexicalArguments): CliDirectory? {
    val sets = arguments.values(PublicCliFlag.SOURCE_SET)
    val directory = arguments[PublicCliFlag.DIRECTORY]
    return if (directory != null || sets.isNotEmpty()) CliDirectory(directory ?: ".", sets.takeIf { it.isNotEmpty() })
    else null
}
