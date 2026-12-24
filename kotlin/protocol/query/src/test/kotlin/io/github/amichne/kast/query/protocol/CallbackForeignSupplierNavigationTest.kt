package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackNavigationDocument
import io.github.amichne.kast.relation.contract.CompleteStaticCallbackGraph
import io.github.amichne.kast.relation.contract.StaticCallbackEdge
import io.github.amichne.kast.traversal.contract.CallbackTraversal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `wrapper(block = { target() })` holds the lambda, and `target` calls `wrapper()` without the argument. The supplier
 * is not the lexical owner, so no route starts at the owner of the lambda.
 */
internal class CallbackForeignSupplierNavigationTest : ForeignCallbackSupplierCase() {
    @Test
    fun `a use that another declaration supplies is an edge the navigation does not support`() {
        val graph = CompleteStaticCallbackGraph.admit(defaultValue(DefaultUse.OMITTED_ARGUMENT)).refined()
        val walked = CallbackTraversal.walk(graph)
        assertEquals(emptyList<StaticCallbackEdge>(), walked.steps.map { it.edge })
        assertEquals(graph.edges.filterIsInstance<StaticCallbackEdge.ImmutableUses>(), walked.unsupported)
        assertEquals(1, walked.unsupported.size)
    }

    @Test
    fun `an omitted argument projects a named navigation gap instead of a contract violation`() {
        val projected =
            defaultValue(DefaultUse.OMITTED_ARGUMENT)
                .projectNavigation(CallbackProjection(fixture.references, fixture.authority))
                as QueryCallbackNavigationDocument.Unproven
        assertEquals(
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY),
            projected.cause,
        )
        assertEquals(emptyList<Any>(), projected.prefix.values)
    }
}
