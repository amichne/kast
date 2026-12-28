package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySubquerySourceDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.contract.isIndexedQueryWord

internal fun PublicToolTextSource.lowerTextSource(): Refinement<QuerySubquerySourceDocument, PublicToolInputFailure> =
    if (!word.isIndexedQueryWord()) {
        rejected(PublicToolParameter.SOURCE_WORD, PublicToolRule.INDEXED_WORD)
    } else {
        when (val admittedScope = (scope ?: PublicToolDefaults.scope).lowerDiscoveryScope()) {
            is Refinement.Rejected -> admittedScope
            is Refinement.Refined ->
                Refinement.Refined(
                    QueryFromDocument.TextWord(
                        word,
                        admittedScope.value,
                        bounded(
                            (declarationKinds ?: PublicToolDefaults.declarationKinds).values.map {
                                it.lowerDiscoveryKind()
                            }
                        ),
                    )
                )
        }
    }

internal fun PublicToolLibrarySource.lowerLibrarySource():
    Refinement<QuerySubquerySourceDocument, PublicToolInputFailure> {
    val name =
        when (val admitted = DeclarationName.admit(declarationName, PublicToolParameter.SOURCE_DECLARATION_NAME)) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> admitted.value
        }
    val owner =
        when (val admitted = PublicQueryPackageName.parse(packageName.value)) {
            is Refinement.Rejected -> return rejected(PublicToolParameter.SOURCE_PACKAGE, PublicToolRule.PACKAGE_NAME)
            is Refinement.Refined -> admitted.value
        }
    return Refinement.Refined(QueryFromDocument.Library(name.text, proven(ProtocolText.parse(owner.value))))
}

internal fun PublicToolDeclarationKeySource.lowerDeclarationKeySource():
    Refinement<QuerySubquerySourceDocument, PublicToolInputFailure> =
    when (val key = DeclarationKeyDocument.parse(declarationKey.value)) {
        is Refinement.Rejected -> rejected(PublicToolParameter.SOURCE_DECLARATION_KEY, PublicToolRule.DECLARATION_KEY)
        is Refinement.Refined ->
            when (val admittedScope = (scope ?: PublicToolDefaults.scope).lowerDiscoveryScope()) {
                is Refinement.Rejected -> admittedScope
                is Refinement.Refined ->
                    Refinement.Refined(QueryFromDocument.DeclarationKey(key.value, admittedScope.value))
            }
    }

internal fun PublicToolScope.lowerDiscoveryScope(): Refinement<QueryScopeDocument, PublicToolInputFailure> =
    when (this) {
        is PublicToolDirectoryScope ->
            when (val path = WorkspaceRelativePath.parse(relativeDirectoryPath.value)) {
                is Refinement.Rejected ->
                    rejected(PublicToolParameter.DIRECTORY, PublicToolRule.WORKSPACE_RELATIVE_PATH)
                is Refinement.Refined ->
                    Refinement.Refined(
                        QueryScopeDocument(
                            sourceSetNames,
                            QueryDirectoryScopeDocument(
                                proven(ProtocolText.parse(path.value.value)),
                                containment(includeSubdirectories ?: PublicToolDefaults.includeSubdirectories),
                            ),
                            null,
                        )
                    )
            }
        is PublicToolPackageScope ->
            when (val name = PublicQueryPackageName.parse(packageName.value)) {
                is Refinement.Rejected -> rejected(PublicToolParameter.PACKAGE, PublicToolRule.PACKAGE_NAME)
                is Refinement.Refined ->
                    Refinement.Refined(
                        QueryScopeDocument(
                            sourceSetNames,
                            null,
                            QueryPackageScopeDocument(
                                proven(ProtocolText.parse(name.value.value)),
                                containment(includeSubpackages ?: PublicToolDefaults.includeSubpackages),
                            ),
                        )
                    )
            }
    }

private fun containment(recursive: Boolean): QueryContainmentDocument =
    if (recursive) QueryContainmentDocument.DESCENDANTS else QueryContainmentDocument.DIRECT

internal fun PublicToolDeclarationKinds.lowerDiscoveryKind(): QueryDeclarationKindDocument =
    when (this) {
        PublicToolDeclarationKinds.CLASS -> QueryDeclarationKindDocument.CLASS
        PublicToolDeclarationKinds.ENUM_ENTRY -> QueryDeclarationKindDocument.ENUM_ENTRY
        PublicToolDeclarationKinds.FUNCTION -> QueryDeclarationKindDocument.FUNCTION
        PublicToolDeclarationKinds.PROPERTY -> QueryDeclarationKindDocument.PROPERTY
        PublicToolDeclarationKinds.TYPE_ALIAS -> QueryDeclarationKindDocument.TYPE_ALIAS
    }

internal fun PublicToolAllDeclarationKinds.lowerDiscoveryKind(): QueryDeclarationKindDocument =
    when (this) {
        PublicToolAllDeclarationKinds.CLASS -> QueryDeclarationKindDocument.CLASS
        PublicToolAllDeclarationKinds.CONSTRUCTOR -> QueryDeclarationKindDocument.CONSTRUCTOR
        PublicToolAllDeclarationKinds.ENUM_ENTRY -> QueryDeclarationKindDocument.ENUM_ENTRY
        PublicToolAllDeclarationKinds.FUNCTION -> QueryDeclarationKindDocument.FUNCTION
        PublicToolAllDeclarationKinds.PROPERTY -> QueryDeclarationKindDocument.PROPERTY
        PublicToolAllDeclarationKinds.TYPE_ALIAS -> QueryDeclarationKindDocument.TYPE_ALIAS
    }

/**
 * A declaration name as the compiler spells it, without the backticks that source writes around `does a thing`. Text in
 * backticks is always a name. Text without them can also be a signature or a pattern, and neither is admitted. The
 * spelling remains unchanged; no qualification stripping, wildcard expansion or fuzzy retry.
 */
@JvmInline
internal value class DeclarationName private constructor(val text: ProtocolText) {
    companion object {
        /** The longest declaration name a search admits. */
        private const val MAX_NAME_LENGTH = 256

        /** Each name that Kotlin accepts for the JVM, between its backticks. */
        private val QUOTED = Regex("""`([^\p{Cc}`.;:\[\]/<>\\]+)`""")

        /**
         * A name without its backticks. It starts with a letter, a digit or an underscore, and has no `*`, `"` or `|`:
         * Kotlin permits these three with a warning, and here a `*` is a pattern.
         */
        private val BARE = Regex("""[\p{L}\p{N}_](?:[^\p{Cc}`.;:\[\]/<>\\*"|]*[^\p{Cc}\s`.;:\[\]/<>\\*"|])?""")

        /** A call or a signature, such as `run()` or `run(Int, String)`. The name `run() returns 1` is neither. */
        private val SIGNATURE = Regex("""[\p{L}_][\p{L}\p{N}_]*\([^()]*\)""")

        fun admit(
            text: ProtocolText,
            parameter: PublicToolParameter,
        ): Refinement<DeclarationName, PublicToolInputFailure> {
            val quoted = QUOTED.matchEntire(text.value)?.groupValues?.get(1)
            val name = quoted ?: text.value.takeIf { BARE.matches(it) && !SIGNATURE.matches(it) }
            return if (name.isNullOrBlank() || name.length > MAX_NAME_LENGTH) {
                rejected(parameter, PublicToolRule.SIMPLE_NAME)
            } else Refinement.Refined(DeclarationName(proven(ProtocolText.parse(name))))
        }
    }
}

internal fun PublicToolSearchSource.lowerSearchSource():
    Refinement<QuerySubquerySourceDocument, PublicToolInputFailure> {
    val admittedName =
        when (val result = DeclarationName.admit(declarationName, PublicToolParameter.SOURCE_DECLARATION_NAME)) {
            is Refinement.Rejected -> return result
            is Refinement.Refined -> result.value
        }
    val admittedScope =
        when (val result = (scope ?: PublicToolDefaults.scope).lowerDiscoveryScope()) {
            is Refinement.Rejected -> return result
            is Refinement.Refined -> result.value
        }
    return Refinement.Refined(
        QueryFromDocument.Symbols(
            QueryMatchDocument.Name(
                text = admittedName.text,
                matching =
                    when (nameMatch ?: PublicToolDefaults.nameMatch) {
                        PublicToolNameMatch.EXACT -> SymbolDiscoveryMatchDocument.EXACT_NAME
                        PublicToolNameMatch.FUZZY -> SymbolDiscoveryMatchDocument.FUZZY
                    },
                locals =
                    when (localDeclarations ?: PublicToolDefaults.localDeclarations) {
                        PublicToolLocalDeclarations.EXCLUDE -> QueryLocalDeclarationsDocument.EXCLUDE
                        PublicToolLocalDeclarations.INCLUDE -> QueryLocalDeclarationsDocument.INCLUDE
                    },
            ),
            admittedScope,
            bounded((declarationKinds ?: PublicToolDefaults.declarationKinds).values.map { it.lowerDiscoveryKind() }),
        )
    )
}

private fun rejected(parameter: PublicToolParameter, rule: PublicToolRule) =
    Refinement.Rejected(PublicToolInputFailure.Parameter(parameter, rule))
