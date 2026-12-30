package io.github.amichne.kast.protocol.registry

import io.github.amichne.kast.protocol.contract.CanonicalOperation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CanonicalOperationDefinitionsTest {
    @Test
    fun `production registry owns exactly nine distinct typed operation definitions`() {
        val definitions = CanonicalOperationDefinitions.all
        val expectedIds =
            listOf(
                "workspace.lifecycle",
                "query.run",
                "source.read",
                "diagnostic.check",
                "declared-effects.check",
                "call-replacement.plan",
                "inspection.run",
                "change.run",
                "change.plan",
                "change.apply",
                "change.recover",
                "change.restore",
                "change.cleanup",
            )

        assertEquals(expectedIds, CanonicalOperation.entries.map { it.id.value })
        assertEquals(CanonicalOperation.entries, definitions.map { it.operation })
        assertEquals(13, definitions.map { it.requestType }.toSet().size)
        assertEquals(13, definitions.map { it.resultType }.toSet().size)
        assertEquals(13, definitions.map { it.qualificationType }.toSet().size)
        assertEquals(13, definitions.map { it.rejectionType }.toSet().size)
        assertEquals(13, definitions.map { it.schema }.toSet().size)
        assertEquals(definitions, CanonicalOperationDefinitions.registry.definitions)
    }

    @Test
    fun `canonical definitions advertise their exact schema revisions`() {
        val definitions = CanonicalOperationDefinitions.all
        definitions.forEach { definition ->
            val version =
                when (definition.operation) {
                    CanonicalOperation.SOURCE_READ -> 7
                    CanonicalOperation.DIAGNOSTIC_CHECK -> 6
                    CanonicalOperation.QUERY_RUN -> 11
                    CanonicalOperation.CHANGE_APPLY -> 6
                    CanonicalOperation.CHANGE -> 5
                    CanonicalOperation.CHANGE_PLAN -> 4
                    CanonicalOperation.CHANGE_RECOVER,
                    CanonicalOperation.DECLARED_EFFECTS_CHECK -> 3
                    CanonicalOperation.CALL_REPLACEMENT_PLAN,
                    CanonicalOperation.INSPECTION_RUN,
                    CanonicalOperation.CHANGE_RESTORE,
                    CanonicalOperation.CHANGE_CLEANUP -> 1
                    CanonicalOperation.WORKSPACE_LIFECYCLE -> 2
                }
            assertEquals("kast.${definition.operation.id.value}.v$version", definition.schema.value)
        }
    }
}
