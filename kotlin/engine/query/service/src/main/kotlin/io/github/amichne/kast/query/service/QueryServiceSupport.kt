@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.query.service

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryArrivalEvidence
import io.github.amichne.kast.query.contract.QueryBindingRow
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryDeclarationKinds
import io.github.amichne.kast.query.contract.QueryDiscoverySyntax
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryRelationOmission
import io.github.amichne.kast.query.contract.QueryScope
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QuerySymbolFacts
import io.github.amichne.kast.query.contract.QuerySymbolSource
import io.github.amichne.kast.query.contract.QueryTextDiscoverySyntax
import io.github.amichne.kast.query.contract.QueryWalkArrival
import io.github.amichne.kast.query.contract.QueryWalkObservation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.source.contract.Containment
import io.github.amichne.kast.source.contract.DeclarationKind
import io.github.amichne.kast.source.contract.DeclarationKindSelection
import io.github.amichne.kast.source.contract.EntityFilter
import io.github.amichne.kast.source.contract.EntitySelection
import io.github.amichne.kast.source.contract.LineCount
import io.github.amichne.kast.source.contract.RegionSelection
import io.github.amichne.kast.source.contract.SourceEntityLimit
import io.github.amichne.kast.source.contract.SourceReadAnchor
import io.github.amichne.kast.source.contract.SourceReadPage
import io.github.amichne.kast.source.contract.SourceReadRequest
import io.github.amichne.kast.source.contract.SourceTextByteLimit
import io.github.amichne.kast.source.contract.TextProjection
import io.github.amichne.kast.source.contract.VisibilitySelection
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateLocation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolSelector
import java.nio.charset.StandardCharsets

private const val SOURCE_CONTEXT_LINES = 5
// The optional nameOffset field and up to ten decimal digits.
private const val NAME_OFFSET_PROJECTION_BYTES = 24L
private const val SOURCE_WINDOW_PROJECTION_OVERHEAD_BYTES = 64L
private const val BINDING_ROW_PROJECTION_OVERHEAD_BYTES = 256L
private const val RELATION_OMISSION_PROJECTION_MULTIPLIER = 4
private const val WALK_OBSERVATION_PROJECTION_MULTIPLIER = 4L

/** SYMBOL already owns every Kotlin declaration family, including classes. */
internal fun discoveryKinds(syntax: QueryDiscoverySyntax): List<SymbolNameDiscoveryKind> =
    listOf(
        if (syntax.declarationKinds.values.toSet() == setOf(CompilerSymbolKind.CLASSLIKE)) SymbolNameDiscoveryKind.CLASS
        else SymbolNameDiscoveryKind.SYMBOL
    )

internal fun constraints(
    syntax: QueryDiscoverySyntax,
    discoveryKind: SymbolNameDiscoveryKind,
): SymbolDiscoveryConstraints {
    check(discoveryKind != SymbolNameDiscoveryKind.FILE)
    return constraints(syntax.scope, syntax.declarationKinds)
}

internal fun constraints(syntax: QueryTextDiscoverySyntax): SymbolDiscoveryConstraints =
    constraints(syntax.scope, syntax.declarationKinds)

private fun constraints(scope: QueryScope, kinds: QueryDeclarationKinds): SymbolDiscoveryConstraints {
    val admittedKinds = SymbolDiscoveryDeclarationKinds.from(kinds.values.toSet()).refined()
    return when (scope) {
        QueryScope.Unrestricted ->
            SymbolDiscoveryConstraints(directory = null, packageName = null, declarationKinds = admittedKinds)
        is QueryScope.Restricted ->
            SymbolDiscoveryConstraints(
                sourceSets = scope.sourceSets,
                directory = scope.directory,
                packageName = scope.packageName,
                declarationKinds = admittedKinds,
            )
        is QueryScope.Library ->
            SymbolDiscoveryConstraints(
                directory = null,
                packageName = scope.packageName,
                declarationKinds = admittedKinds,
            )
    }
}

internal fun QueryScope.libraryPolicy(): SymbolLibraryPolicy =
    when (this) {
        QueryScope.Unrestricted,
        is QueryScope.Restricted -> SymbolLibraryPolicy.EXCLUDE
        is QueryScope.Library -> SymbolLibraryPolicy.INCLUDE
    }

/** The native library scope also contains source. A library question selects only compiled declarations. */
internal fun QueryScope.admits(selection: SymbolDiscoverySelection): Boolean =
    when (this) {
        QueryScope.Unrestricted,
        is QueryScope.Restricted -> true
        is QueryScope.Library -> {
            val declaration = selection.candidate.location as? SymbolDiscoveryCandidateLocation.Declaration
            declaration?.file is SymbolDiscoveryFileIdentity.External
        }
    }

internal fun visibilityRequest(
    symbol: SymbolSelector,
    state: QueryExecutionState,
    resources: io.github.amichne.kast.kernel.ResourceBudget,
): SourceReadRequest =
    SourceReadRequest(
        anchor = SourceReadAnchor.Symbol(symbol),
        region = RegionSelection.Anchor,
        entities =
            EntitySelection.matching(
                    Containment.SELF,
                    listOf(
                        EntityFilter.Declarations(
                            DeclarationKindSelection.from(setOf(symbol.kind.toDeclarationKind())).refined(),
                            VisibilitySelection.Any,
                        )
                    ),
                )
                .refined(),
        text = TextProjection.None,
        entityLimit = SourceEntityLimit.parse(1).refined(),
        textByteLimit = SourceTextByteLimit.parse(state.request.budget.returnedBytes.value.coerceAtLeast(1L)).refined(),
        page = SourceReadPage.First,
        resources = resources,
    )

/** Five whole lines on either side of the exact symbol, clipped to its admitted file. */
internal fun sourceWindowRequest(
    symbol: SymbolSelector,
    state: QueryExecutionState,
    resources: io.github.amichne.kast.kernel.ResourceBudget,
): SourceReadRequest =
    SourceReadRequest(
        anchor = SourceReadAnchor.Symbol(symbol),
        region = RegionSelection.File,
        entities = EntitySelection.None,
        text =
            TextProjection.window(
                LineCount.parse(SOURCE_CONTEXT_LINES).refined(),
                LineCount.parse(SOURCE_CONTEXT_LINES).refined(),
            ),
        entityLimit = SourceEntityLimit.parse(1).refined(),
        textByteLimit = SourceTextByteLimit.parse(state.sourceWindowBytes.value).refined(),
        page = SourceReadPage.First,
        resources = resources,
    )

private fun CompilerSymbolKind.toDeclarationKind(): DeclarationKind =
    when (this) {
        CompilerSymbolKind.CLASSLIKE -> DeclarationKind.CLASSLIKE
        CompilerSymbolKind.CONSTRUCTOR -> DeclarationKind.CONSTRUCTOR
        CompilerSymbolKind.ENUM_ENTRY -> DeclarationKind.ENUM_ENTRY
        CompilerSymbolKind.FUNCTION -> DeclarationKind.FUNCTION
        CompilerSymbolKind.PROPERTY -> DeclarationKind.PROPERTY
        CompilerSymbolKind.TYPE_ALIAS -> DeclarationKind.TYPE_ALIAS
    }

internal fun RelationFact.toQuerySymbol(
    prior: List<RelationFact>,
    state: QueryExecutionState,
): QuerySymbol {
    val expanded = if (source.fingerprint == subject.fingerprint) target else source
    val selector =
        when (expanded) {
            is RelationEndpoint.Subject -> expanded.selector
            is RelationEndpoint.Resolved -> expanded.selector()
        }
    return QuerySymbol(
        SymbolDescription.from(selector),
        state.boundConnections(prior + this),
        arrival = QueryArrivalEvidence.Proven.one(this),
    )
}

internal fun QuerySymbol.projectedUtf8Size(): Long =
    saturatedSum(
        listOf(
            description.selector.projectedUtf8Size(),
            if (description.nameOffset == null) 0L else NAME_OFFSET_PROJECTION_BYTES,
            when (val projected = source) {
                is QuerySymbolSource.Returned ->
                    projected.value.text.utf8Size() + SOURCE_WINDOW_PROJECTION_OVERHEAD_BYTES
                QuerySymbolSource.Pending,
                is QuerySymbolSource.Rejected,
                is QuerySymbolSource.Withheld -> 0L
            },
            when (val projected = facts) {
                is QuerySymbolFacts.Returned -> projected.value.toString().utf8Size()
                QuerySymbolFacts.Pending,
                is QuerySymbolFacts.Rejected -> 0L
            },
            textMatches.projectedUtf8Size(),
        ) +
            connections.map { it.canonicalProjection().utf8Size() } +
            (walkArrival as? QueryWalkArrival.Proven)?.records.orEmpty().map { it.canonicalProjection().utf8Size() }
    )

internal fun QueryBindingRow.projectedUtf8Size(): Long =
    saturatedSum(
        listOf(
            left.name.value.utf8Size(),
            left.value.symbol.projectedUtf8Size(),
            right.name.value.utf8Size(),
            right.value.symbol.projectedUtf8Size(),
            BINDING_ROW_PROJECTION_OVERHEAD_BYTES,
        )
    )

internal fun QueryItemFailure.projectedUtf8Size(): Long =
    when (this) {
        is QueryItemFailure.Refinement ->
            saturatedAdd(
                candidate.candidate.projectedUtf8Size().value,
                reason.name.utf8Size(),
            )
        is QueryItemFailure.ExactReference ->
            saturatedAdd(
                selector.projectedUtf8Size(),
                reason.name.utf8Size(),
            )
        is QueryItemFailure.Visibility ->
            saturatedAdd(
                selector.projectedUtf8Size(),
                reason.name.utf8Size(),
            )
        is QueryItemFailure.PredicateUnproven -> selector.projectedUtf8Size()
        is QueryItemFailure.Source -> selector.projectedUtf8Size() + reason.toString().utf8Size()
        is QueryItemFailure.Facts -> selector.projectedUtf8Size() + reason.toString().utf8Size()
        is QueryItemFailure.Relation ->
            saturatedSum(listOf(selector.projectedUtf8Size(), meaning.toString().utf8Size(), reason.name.utf8Size()))
        is QueryItemFailure.Walk ->
            saturatedSum(
                listOf(selector.projectedUtf8Size(), meaning.toString().utf8Size(), reason.toString().utf8Size())
            )
        is QueryItemFailure.CallAbsence -> selector.projectedUtf8Size() + reason.toString().utf8Size()
    }

internal fun QueryRelationOmission.projectedUtf8Size(): Long {
    val evidenceBytes = evidence.toString().utf8Size()
    return saturatedAdd(
        subject.projectedUtf8Size(),
        saturatedSum(List(RELATION_OMISSION_PROJECTION_MULTIPLIER) { evidenceBytes }),
    )
}

internal fun QueryWalkObservation.projectedUtf8Size(): Long =
    saturatedAdd(
        saturatedSum(List(WALK_OBSERVATION_PROJECTION_MULTIPLIER.toInt()) { toString().utf8Size() }),
        callableObservations.sumOf { it.observation.retainedBytes * WALK_OBSERVATION_PROJECTION_MULTIPLIER } +
            callbackObservations.sumOf {
                it.observation.retainedBytes * WALK_OBSERVATION_PROJECTION_MULTIPLIER
            } +
            scopeExclusions.sumOf {
                it.exclusion.canonicalProjection().utf8Size() * WALK_OBSERVATION_PROJECTION_MULTIPLIER
            },
    )

private fun SymbolSelector.projectedUtf8Size(): Long =
    CanonicalMaterial.build {
            append(lease.workspaceRoot.value)
            append('\u0000')
            append(lease.identity.revisionKey)
            append('\u0000')
            append(file.stableValue)
            append('\u0000')
            append(range.startInclusive)
            append('\u0000')
            append(range.endExclusive)
            append('\u0000')
            append(name.value)
            append('\u0000')
            append(kind.name)
            append('\u0000')
            append(signature.canonicalEncoding().value)
            append('\u0000')
            append(compilerIdentity.value)
            append('\u0000')
            append(fingerprint.value)
        }
        .utf8Size()

internal fun String.utf8Size(): Long = toByteArray(StandardCharsets.UTF_8).size.toLong()

private fun saturatedSum(values: List<Long>): Long = values.fold(0L, ::saturatedAdd)

internal fun SymbolDiscoveryOutcome.batch(): SymbolDiscoveryBatch =
    when (this) {
        is SymbolDiscoveryOutcome.Complete -> batch
        is SymbolDiscoveryOutcome.Qualified -> batch
    }

internal fun Int.queryCount(): QueryCount =
    when (val parsed = QueryCount.parse(this)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("A collection size cannot be negative")
    }

private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Internally derived query value violated its invariant: $failure")
    }

internal fun io.github.amichne.kast.query.contract.QueryOccurrence.projectedUtf8Size(): Long =
    when (this) {
        is io.github.amichne.kast.query.contract.QueryOccurrence.Reference -> value.projectedUtf8Size()
        is io.github.amichne.kast.query.contract.QueryOccurrence.Declaration ->
            symbol.projectedUtf8Size() + fact.canonicalProjection().utf8Size()
    }
