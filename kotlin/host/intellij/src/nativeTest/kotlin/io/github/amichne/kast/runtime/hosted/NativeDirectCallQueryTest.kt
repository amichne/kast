package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.CALL
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.DOCUMENTATION
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.FUNCTION_VALUE
import kotlinx.coroutines.runBlocking

/** The query of a rule against direct calls: from the key of one overload to each of its references in one scope. */
internal class NativeDirectCallQueryTest : NativeDeclarationKeyCase() {
    fun testAKeyFindsEachReferenceToItsOverloadAndNoOther() = runBlocking {
        val fixture = generatedCheckout(mapOf("main/demo/Save.kt" to SAVE, "gen/demo/Gen.kt" to GENERATED))

        assertEquals(
            listOf(
                "Gen.kt" to CALL,
                "Save.kt" to DOCUMENTATION,
                "Save.kt" to CALL,
                "Save.kt" to CALL,
                "Save.kt" to CALL,
                "Save.kt" to FUNCTION_VALUE,
            ),
            fixture.references("v1:function:demo.save:(kotlin.String)", INCLUDE),
        )
        assertEquals(
            listOf("Save.kt" to CALL),
            fixture.references("v1:function:demo.save:(kotlin.Int)", INCLUDE),
        )
        assertEquals(
            emptyList<Any>(),
            fixture.references("v1:function:demo.unused:()", INCLUDE),
        )
    }

    fun testAScopeWithoutGeneratedSourcesLeavesTheirCallsOut() = runBlocking {
        val fixture = generatedCheckout(mapOf("main/demo/Save.kt" to SAVE, "gen/demo/Gen.kt" to GENERATED))

        val files = fixture.references("v1:function:demo.save:(kotlin.String)", EXCLUDE).map { it.first }
        assertEquals(listOf("Save.kt"), files.distinct())
    }

    /** Every occurrence of a complete answer, by file and by place in the file. */
    private suspend fun NativeScopedTraceFixture.references(
        key: String,
        generated: QueryDiscoveryInclusionPolicyDocument,
    ): List<Pair<String, RelationReferenceUsageDocument>> {
        val scope =
            QueryExpansionScopeDocument.Sources(
                sourceSets = packetQueryList(listOf(packetQueryText("main"))),
                directory = null,
                sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
                generatedSources = generated,
            )
        val step = QueryStepDocument.Related(RelationKindDocument.REFERENCES, scope)
        val answer = answer(run(source(key), step).copy(output = QueryOutputDocument.Occurrences))
        return (answer as OperationOutcome.Complete)
            .evidence
            .payload
            .items
            .values
            .map { (it as QueryResultItemDocument.ReferenceOccurrence).occurrence }
            .sortedWith(compareBy({ it.occurrence.file.value }, { it.occurrence.range.startInclusive.value }))
            .map { it.occurrence.file.value.substringAfterLast('/') to it.usage }
    }
}

private val INCLUDE = QueryDiscoveryInclusionPolicyDocument.INCLUDE
private val EXCLUDE = QueryDiscoveryInclusionPolicyDocument.EXCLUDE

private val SAVE =
    """
    package demo
    /** See [save]. */
    fun save(value: String) = 1
    fun save(value: Int) = 2
    fun unused() = 3
    fun twice() { save("a"); save("b") }
    fun named() = save(value = "c")
    fun other() = save(1)
    fun runs(action: (String) -> Int) = action("d")
    fun reference() = runs(::save)
    """
        .trimIndent()

private val GENERATED =
    """
    package demo
    fun generated() = save("generated")
    """
        .trimIndent()
