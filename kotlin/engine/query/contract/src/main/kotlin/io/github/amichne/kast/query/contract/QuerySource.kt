package io.github.amichne.kast.query.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceOffset
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWord
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** Closed discovery meaning. Enumeration never overloads blank text as a wildcard. */
sealed interface QueryMatch {
    data object All : QueryMatch

    data class Name(
        val pattern: SymbolDiscoveryPattern,
        val policy: SymbolDiscoveryMatch,
        val locals: SymbolLocalDeclarationPolicy,
    ) : QueryMatch

    /** Every copy of the function that [key] names, or its overloads when it has no copy, in [QueryScope.Library]. */
    data class LibraryFunction(val key: DeclarationKey.Library) : QueryMatch
}

enum class QueryCollectionFailure {
    EMPTY,
    MIXED_LEASE,
}

/** Non-empty declaration kinds requested from one discovery domain. */
class QueryDeclarationKinds private constructor(val values: List<CompilerSymbolKind>) {
    companion object {
        fun from(raw: Set<CompilerSymbolKind>): Refinement<QueryDeclarationKinds, QueryCollectionFailure> =
            if (raw.isEmpty()) {
                Refinement.Rejected(QueryCollectionFailure.EMPTY)
            } else {
                Refinement.Refined(QueryDeclarationKinds(raw.sortedBy { it.ordinal }))
            }
    }

    override fun equals(other: Any?): Boolean = other is QueryDeclarationKinds && values == other.values

    override fun hashCode(): Int = values.hashCode()
}

/** Intersected semantic discovery domain. */
sealed interface QueryScope {
    data object Unrestricted : QueryScope

    data class Restricted(
        val sourceSets: SymbolDiscoverySourceSets,
        val directory: SymbolDiscoveryDirectoryConstraint?,
        val packageName: SymbolDiscoveryPackageConstraint?,
    ) : QueryScope

    /** Compiled declarations of imported dependencies. Source ownership constraints have no meaning here. */
    data class Library(val packageName: SymbolDiscoveryPackageConstraint) : QueryScope
}

data class QueryDiscoverySyntax(
    val match: QueryMatch,
    val scope: QueryScope,
    val declarationKinds: QueryDeclarationKinds,
)

/** Indexed whole-word matches projected to their exact containing declarations. */
data class QueryTextDiscoverySyntax(
    val word: SymbolDiscoveryWord,
    val scope: QueryScope,
    val declarationKinds: QueryDeclarationKinds,
)

/** Non-empty exact references whose generation authority cannot be reconstructed from text. */
class QueryExactReferences private constructor(val values: List<SymbolSelector>) {
    companion object {
        fun from(raw: List<SymbolSelector>): Refinement<QueryExactReferences, QueryCollectionFailure> {
            if (raw.isEmpty()) return Refinement.Rejected(QueryCollectionFailure.EMPTY)
            val lease = raw.first().lease
            return if (raw.any { it.lease != lease }) {
                Refinement.Rejected(QueryCollectionFailure.MIXED_LEASE)
            } else {
                Refinement.Refined(QueryExactReferences(java.util.List.copyOf(raw)))
            }
        }
    }

    override fun equals(other: Any?): Boolean = other is QueryExactReferences && values == other.values

    override fun hashCode(): Int = values.hashCode()
}

/** A named declaration containing this UTF-16 offset in one workspace file. */
data class QueryContainingDeclaration(val file: CanonicalWorkspaceFilePath, val offset: SymbolDiscoverySourceOffset)

sealed interface QuerySourceSyntax {
    data class Impact(val source: QueryImpactSource) : QuerySourceSyntax

    data class Symbols(val discovery: QueryDiscoverySyntax) : QuerySourceSyntax

    data class Text(val discovery: QueryTextDiscoverySyntax) : QuerySourceSyntax

    data class Location(val target: QueryContainingDeclaration) : QuerySourceSyntax

    data class ExactReferences(val references: QueryExactReferences) : QuerySourceSyntax

    data class Retained(val result: QueryRetainedResult) : QuerySourceSyntax
}
