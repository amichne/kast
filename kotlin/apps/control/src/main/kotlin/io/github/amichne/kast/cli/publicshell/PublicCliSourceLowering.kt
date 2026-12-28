package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// Source selection for flag ingress: exactly one source, and each source rejects the scopes it cannot use.
internal fun parseSource(arguments: LexicalArguments): Refinement<CliSource, PublicCliArgumentFailure> {
    val name = arguments[PublicCliFlag.NAME]
    if (selectedSources(arguments) != 1) return Refinement.Rejected(PublicCliInvocationFailure.INVALID_SOURCE)
    if (arguments.has(PublicCliFlag.FLOW) && !arguments.has(PublicCliFlag.IMPACT_SEED))
        return PublicCliFlag.FLOW.conflicts(PublicCliCombination.FLOW_WITH_SEED)
    val library = arguments[PublicCliFlag.LIBRARY]
    if (library != null) return parseLibrarySource(arguments, name, library)
    if (name != null) return parseSearchSource(arguments, name)
    if (arguments.has(PublicCliFlag.ALL)) return parseAllSource(arguments)
    val key = arguments[PublicCliFlag.KEY]
    if (key != null) return parseKeySource(arguments, key)
    sourceScopeFlags.firstOrNull(arguments::has)?.let { scope ->
        return scope.conflicts(PublicCliCombination.SCOPE_WITH_SEARCH)
    }
    return parseIdentitySource(arguments)
}

/** Only searches, enumerations and keys take a source scope; every other source rejects one. */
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
            arguments.has(PublicCliFlag.KEY),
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
        else -> Refinement.Rejected(PublicCliInvocationFailure.INVALID_SOURCE)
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
            return PublicCliFlag.IMPACT_SEED.invalidValue()
        } catch (_: IllegalArgumentException) {
            return PublicCliFlag.IMPACT_SEED.invalidValue()
        }
    if (flow == null) return Refinement.Refined(CliSource.Impact(listOf(producer)))
    return when (val selected = parseImpactFlow(flow)) {
        is Refinement.Rejected -> selected
        is Refinement.Refined -> Refinement.Refined(CliSource.Impact(listOf(producer), flow = selected.value))
    }
}

internal fun parseImpactFlow(raw: String): Refinement<QueryImpactFlowDocument, PublicCliArgumentFailure> =
    QueryImpactFlowDocument.entries.singleOrNull { it.spelling == raw }?.let { Refinement.Refined(it) }
        ?: PublicCliFlag.FLOW.invalidValue()

/** A library search needs an exact name, and it rejects source scopes instead of ignoring them. */
private fun parseLibrarySource(
    arguments: LexicalArguments,
    name: String?,
    library: String,
): Refinement<CliSource, PublicCliArgumentFailure> {
    if (name == null) return PublicCliFlag.LIBRARY.conflicts(PublicCliCombination.LIBRARY_WITH_NAME)
    sourceScopeFlags.firstOrNull(arguments::has)?.let { scope ->
        return scope.conflicts(PublicCliCombination.SCOPE_WITH_SEARCH)
    }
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
            else -> return PublicCliFlag.NAME_MATCH.invalidValue()
        }
    val kinds = parseKinds(arguments, CliKind.entries, CliKind::spelling) ?: return PublicCliFlag.KIND.invalidValue()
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
    listOf(PublicCliFlag.NAME_MATCH, PublicCliFlag.LOCALS).firstOrNull(arguments::has)?.let { search ->
        return search.conflicts(PublicCliCombination.SEARCH_WITH_NAME)
    }
    val kinds =
        parseKinds(arguments, CliAllKind.entries, CliAllKind::spelling) ?: return PublicCliFlag.KIND.invalidValue()
    return Refinement.Refined(CliSource.All(kinds.takeIf { it.isNotEmpty() }, directoryScope(arguments)))
}

/** A key states the kind and the name, so only a place can narrow it. */
private fun parseKeySource(arguments: LexicalArguments, key: String): Refinement<CliSource, PublicCliArgumentFailure> =
    listOf(PublicCliFlag.KIND, PublicCliFlag.NAME_MATCH, PublicCliFlag.LOCALS)
        .firstOrNull(arguments::has)
        ?.conflicts(PublicCliCombination.KEY_WITH_SCOPE)
        ?: Refinement.Refined(CliSource.DeclarationKey(key, directoryScope(arguments)))

private fun <K> parseKinds(arguments: LexicalArguments, kinds: List<K>, spelling: (K) -> String): List<K>? =
    arguments.values(PublicCliFlag.KIND).map { raw -> kinds.singleOrNull { spelling(it) == raw } ?: return null }

private fun directoryScope(arguments: LexicalArguments): CliDirectory? {
    val sets = arguments.values(PublicCliFlag.SOURCE_SET)
    val directory = arguments[PublicCliFlag.DIRECTORY]
    return if (directory != null || sets.isNotEmpty()) CliDirectory(directory ?: ".", sets.takeIf { it.isNotEmpty() })
    else null
}
