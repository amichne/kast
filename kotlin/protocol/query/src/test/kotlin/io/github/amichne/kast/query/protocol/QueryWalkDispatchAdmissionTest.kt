package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QueryWalkDispatchDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.query.contract.QueryStepSyntax
import io.github.amichne.kast.traversal.contract.TraversalDispatch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class QueryWalkDispatchAdmissionTest {
    @Test
    fun `a callers walk admits each dispatch`() {
        for ((document, admitted) in
            listOf(
                QueryWalkDispatchDocument.DECLARED to TraversalDispatch.DECLARED,
                QueryWalkDispatchDocument.THROUGH_SUPERS to TraversalDispatch.THROUGH_SUPERS,
            )) {
            val step = QueryStepDocument.Walk(RelationKindDocument.CALLERS, dispatch = document)
            assertEquals(admitted, (step.syntax() as QueryStepSyntax.Walk).dispatch)
        }
    }

    @Test
    fun `only a callers walk can follow supers`() {
        for (relation in RelationKindDocument.entries.filter { it != RelationKindDocument.CALLERS }) {
            val step = QueryStepDocument.Walk(relation, dispatch = QueryWalkDispatchDocument.THROUGH_SUPERS)
            assertNull(step.syntax(), relation.name)
        }
    }

    @Test
    fun `declared dispatch keeps the prior encoded walk`() {
        val encoded =
            Json.encodeToJsonElement(
                    QueryStepDocument.serializer(),
                    QueryStepDocument.Walk(RelationKindDocument.CALLERS),
                )
                .jsonObject
        assertFalse("dispatch" in encoded)
        val through =
            Json.encodeToJsonElement(
                    QueryStepDocument.serializer(),
                    QueryStepDocument.Walk(
                        RelationKindDocument.CALLERS,
                        dispatch = QueryWalkDispatchDocument.THROUGH_SUPERS,
                    ),
                )
                .jsonObject
        assertEquals(
            QueryStepDocument.Walk(RelationKindDocument.CALLERS, dispatch = QueryWalkDispatchDocument.THROUGH_SUPERS),
            Json.decodeFromJsonElement(QueryStepDocument.serializer(), through),
        )
    }
}
