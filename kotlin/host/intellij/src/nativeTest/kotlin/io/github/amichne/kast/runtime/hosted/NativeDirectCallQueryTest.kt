package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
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

    /** A rule can forbid the function of either interface, and `Joined` inherits it from both. */
    fun testAnInheritedFunctionIsCalledForEachInterfaceThatDeclaresIt() = runBlocking {
        val fixture = generatedCheckout(mapOf("main/demo/Joined.kt" to JOINED, "gen/demo/Gen.kt" to GENERATED_ALONE))

        for (owner in listOf("Left", "Right")) assertEquals(
            owner,
            listOf("Joined.kt" to CALL),
            fixture.references("v1:function:demo.$owner.shared:()", INCLUDE),
        )
    }

    /** The rule reads a partial answer, so a scope that selects no source must not look like a scope without a call. */
    fun testAScopeThatSelectsNoSourceIsNeverACompleteAnswer() = runBlocking {
        val fixture = generatedCheckout(mapOf("main/demo/Save.kt" to SAVE, "gen/demo/Gen.kt" to GENERATED))
        val key = "v1:function:demo.unused:()"
        val scopes = listOf(rule(directory = "src/absent"), rule(sourceSet = "absent"))

        for (scope in scopes) {
            val answer = fixture.answer(references(key, scope).copy(acceptedCompleteness = PARTIAL))
            assertTrue("$scope: $answer", answer is OperationOutcome.Qualified)
        }
        assertTrue(
            fixture.answer(references(key, rule(directory = "src/main")).copy(acceptedCompleteness = PARTIAL))
                is OperationOutcome.Complete
        )
    }

    private fun references(key: String, scope: QueryExpansionScopeDocument) =
        run(source(key), QueryStepDocument.Related(RelationKindDocument.REFERENCES, scope))
            .copy(output = QueryOutputDocument.Occurrences)

    private fun rule(
        directory: String? = null,
        sourceSet: String = "main",
        generated: QueryDiscoveryInclusionPolicyDocument = INCLUDE,
    ) =
        QueryExpansionScopeDocument.Sources(
            sourceSets = packetQueryList(listOf(packetQueryText(sourceSet))),
            directory =
                directory?.let {
                    QueryDirectoryScopeDocument(packetQueryText(it), QueryContainmentDocument.DESCENDANTS)
                },
            sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
            generatedSources = generated,
        )

    /** Every occurrence of a complete answer, by file and by place in the file. */
    private suspend fun NativeScopedTraceFixture.references(
        key: String,
        generated: QueryDiscoveryInclusionPolicyDocument,
    ): List<Pair<String, RelationReferenceUsageDocument>> {
        val answer = answer(references(key, rule(generated = generated)))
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

private val PARTIAL = QueryAcceptedCompletenessDocument.PARTIAL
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

private val JOINED =
    """
    package demo
    interface Left { fun shared(): Int }
    interface Right { fun shared(): Int }
    interface Joined : Left, Right
    fun member(joined: Joined) = joined.shared()
    """
        .trimIndent()

private val GENERATED_ALONE =
    """
    package demo
    fun generated() = 1
    """
        .trimIndent()
