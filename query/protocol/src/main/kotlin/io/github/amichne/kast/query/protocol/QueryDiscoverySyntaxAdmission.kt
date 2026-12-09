package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.query.contract.QueryDeclarationKinds
import io.github.amichne.kast.query.contract.QueryDiscoverySyntax
import io.github.amichne.kast.query.contract.QueryMatch
import io.github.amichne.kast.query.contract.QueryScope
import io.github.amichne.kast.query.contract.QueryTextDiscoverySyntax
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWord
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName

/** Admits the symbol and text discovery a query reads from: its match, scope and declaration kinds. */
internal fun QueryDiscoveryDocument.syntax(): QueryDiscoverySyntax? {
    val kinds = declarationKinds.values.uniqueValues()?.mapTo(linkedSetOf()) { it.compilerKind() } ?: return null
    val admittedKinds = QueryDeclarationKinds.from(kinds).refinedOrNull() ?: return null
    val admittedScope = scope.syntax() ?: return null
    val queryMatch =
        when (val value = match) {
            QueryMatchDocument.All -> QueryMatch.All
            is QueryMatchDocument.Name ->
                QueryMatch.Name(
                    pattern = SymbolDiscoveryPattern.parse(value.text.value).refinedOrNull() ?: return null,
                    policy = SymbolDiscoveryMatch.valueOf(value.matching.name),
                    locals =
                        when (value.locals) {
                            QueryLocalDeclarationsDocument.INCLUDE -> SymbolLocalDeclarationPolicy.INCLUDE
                            QueryLocalDeclarationsDocument.EXCLUDE -> SymbolLocalDeclarationPolicy.EXCLUDE
                        },
                )
            is QueryMatchDocument.TextWord -> return null
        }
    return QueryDiscoverySyntax(queryMatch, admittedScope, admittedKinds)
}

internal fun QueryFromDocument.TextWord.syntax(): QueryTextDiscoverySyntax? {
    val admittedWord = SymbolDiscoveryWord.parse(word.value).refinedOrNull() ?: return null
    val kinds = declarationKinds.values.uniqueValues()?.mapTo(linkedSetOf()) { it.compilerKind() } ?: return null
    val admittedKinds = QueryDeclarationKinds.from(kinds).refinedOrNull() ?: return null
    return QueryTextDiscoverySyntax(admittedWord, scope.syntax() ?: return null, admittedKinds)
}

private fun QueryScopeDocument.syntax(): QueryScope.Restricted? {
    val admittedSets =
        sourceSets?.let { selection ->
            val names =
                selection.values.uniqueValues()?.mapTo(linkedSetOf()) {
                    WorkspaceSourceSetName.parse(it.value).refinedOrNull() ?: return null
                } ?: return null
            SymbolDiscoverySourceSets.Exact.from(names).refinedOrNull() ?: return null
        } ?: SymbolDiscoverySourceSets.All
    val directory = directory?.let {
        SymbolDiscoveryDirectoryConstraint(
            SymbolDiscoveryDirectory.parse(it.path.value).refinedOrNull() ?: return null,
            SymbolDiscoveryContainment.valueOf(it.containment.name),
        )
    }
    val packageName = packageName?.let {
        SymbolDiscoveryPackageConstraint(
            SymbolDiscoveryPackage.parse(it.name.value).refinedOrNull() ?: return null,
            SymbolDiscoveryContainment.valueOf(it.containment.name),
        )
    }
    return QueryScope.Restricted(admittedSets, directory, packageName)
}

private fun QueryDeclarationKindDocument.compilerKind(): CompilerSymbolKind =
    when (this) {
        QueryDeclarationKindDocument.CLASS -> CompilerSymbolKind.CLASSLIKE
        QueryDeclarationKindDocument.CONSTRUCTOR -> CompilerSymbolKind.CONSTRUCTOR
        QueryDeclarationKindDocument.ENUM_ENTRY -> CompilerSymbolKind.ENUM_ENTRY
        QueryDeclarationKindDocument.FUNCTION -> CompilerSymbolKind.FUNCTION
        QueryDeclarationKindDocument.PROPERTY -> CompilerSymbolKind.PROPERTY
        QueryDeclarationKindDocument.TYPE_ALIAS -> CompilerSymbolKind.TYPE_ALIAS
    }

private fun <Value> List<Value>.uniqueValues(): List<Value>? = takeIf { it.distinct().size == it.size }

private fun <Value, Failure> Refinement<Value, Failure>.refinedOrNull(): Value? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }
