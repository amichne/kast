package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import io.github.amichne.kast.topology.contract.TopologyEdge
import io.github.amichne.kast.topology.contract.TopologyEdgeKind
import io.github.amichne.kast.topology.contract.TopologyNodeIdentity
import io.github.amichne.kast.topology.contract.TopologySnapshotContent
import io.github.amichne.kast.topology.contract.TopologySymbol

/** Exact-location adjacency over one re-admitted immutable snapshot; no live lookup or physical reads. */
internal class SqliteTopologyRelationIndex(content: TopologySnapshotContent) {
    // Preserve every location sharing a compiler identity; the caller still revalidates exact endpoint evidence.
    private val symbolsByCompilerIdentity = content.symbols.groupBy { it.evidence.compilerIdentity }
    private val callsBySource =
        content.edges.filter { it.kind == TopologyEdgeKind.CALL }.groupBy { it.source.nodeIdentity }
    private val edgesByKindAndTarget =
        content.edges.groupBy(TopologyEdge::kind).mapValues { (_, edges) ->
            edges.groupBy { it.target.nodeIdentity }
        }
    private val edgesByKindAndSource =
        content.edges.groupBy(TopologyEdge::kind).mapValues { (_, edges) ->
            edges.groupBy { it.source.nodeIdentity }
        }

    fun candidates(identity: CompilerSymbolIdentity): List<TopologySymbol> =
        symbolsByCompilerIdentity.getOrElse(identity, ::emptyList)

    fun edges(meaning: RelationMeaning, subject: TopologyNodeIdentity): List<TopologyEdge> =
        when (meaning) {
            RelationMeaning.Callees -> callsBySource.getOrElse(subject, ::emptyList)
            RelationMeaning.Callers -> incoming(TopologyEdgeKind.CALL, subject)
            RelationMeaning.References -> incoming(TopologyEdgeKind.REFERENCE, subject)
            RelationMeaning.TypeUses -> incoming(TopologyEdgeKind.TYPE_USE, subject)
            RelationMeaning.Implementations,
            RelationMeaning.Inheritors -> incoming(TopologyEdgeKind.INHERITANCE, subject)
            RelationMeaning.Overrides -> incoming(TopologyEdgeKind.OVERRIDE, subject)
            RelationMeaning.Supers -> transitiveSupers(subject)
        }

    private fun incoming(kind: TopologyEdgeKind, subject: TopologyNodeIdentity): List<TopologyEdge> =
        edgesByKindAndTarget[kind]?.get(subject).orEmpty()

    private fun transitiveSupers(subject: TopologyNodeIdentity): List<TopologyEdge> {
        val pending = ArrayDeque(listOf(subject))
        val visited = linkedSetOf<TopologyNodeIdentity>()
        val emitted = linkedSetOf<TopologyNodeIdentity>()
        val result = mutableListOf<TopologyEdge>()
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (!visited.add(current)) continue
            val next =
                edgesByKindAndSource[TopologyEdgeKind.INHERITANCE].orEmpty()[current].orEmpty() +
                    edgesByKindAndSource[TopologyEdgeKind.OVERRIDE].orEmpty()[current].orEmpty()
            for (edge in next) {
                if (
                    edge.target.evidence.qualifiedIdentity is ExactDeclarationQualifiedIdentity.Available &&
                        (edge.target.evidence.qualifiedIdentity as ExactDeclarationQualifiedIdentity.Available).value ==
                            "kotlin.Any"
                )
                    continue
                if (emitted.add(edge.target.nodeIdentity)) result += edge
                pending += edge.target.nodeIdentity
            }
        }
        return result
    }
}
