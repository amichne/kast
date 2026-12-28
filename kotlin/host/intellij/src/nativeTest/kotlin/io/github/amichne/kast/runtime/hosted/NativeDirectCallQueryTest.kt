package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceFailureKind
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOwnershipDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.CALL
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.DOCUMENTATION
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.FUNCTION_VALUE
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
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

    /** A baseline names the declaration that holds each call by its key, whatever kind of declaration it is. */
    fun testEachCallLeadsToTheKeyOfTheDeclarationThatHoldsIt() = runBlocking {
        val fixture = generatedCheckout(mapOf("main/demo/Holders.kt" to HOLDERS, "gen/demo/Gen.kt" to GENERATED))

        assertEquals(
            mapOf(
                "v1:function:demo.top:()" to 1,
                "v1:property:demo.initial" to 1,
                "v1:property:demo.computed" to 1,
                "v1:function:demo.around:()" to 2,
                "v1:function:demo.Box.member:()" to 1,
                "v1:property:demo.Box.held" to 1,
            ),
            fixture.holders("v1:function:demo.save:(kotlin.String)", rule(generated = EXCLUDE)),
        )
    }

    /** A baseline reads this answer as "the caller is generated", so nothing but a generated caller may give it. */
    fun testOnlyACallerInAGeneratedSourceIsOutsideTheScopeOfItsOwnReference() = runBlocking {
        val fixture = generatedCheckout(mapOf("main/demo/Holders.kt" to HOLDERS, "gen/demo/Gen.kt" to GENERATED))
        val key = "v1:function:demo.save:(kotlin.String)"
        val authored = fixture.callOwners(key, rule(generated = EXCLUDE)).distinct()
        val all = fixture.callOwners(key, rule()).distinct()
        assertEquals(1, all.size - authored.size)

        val answer = fixture.answer(run(references(all)).copy(acceptedCompleteness = PARTIAL))
        val result = (answer as OperationOutcome.Qualified).evidence.payload
        val summary = checkNotNull(result.originalEvidenceSummaryDocument)

        assertEquals(authored.size, result.items.values.size)
        assertEquals(1, summary.failureCount.value)
        assertEquals(listOf(QueryEvidenceFailureKind.EXACT_REFERENCE), summary.failureKinds.values)
        assertEquals(listOf(QueryExactFailureDocument.OUTSIDE_SCOPE), summary.exactReasons.values)
    }

    /** The entry of a baseline stays valid when its declaration moves to another file. */
    fun testAMovedDeclarationKeepsTheKeyThatItsCallLeadsTo() = runBlocking {
        val key = "v1:function:demo.save:(kotlin.String)"
        val expected = mapOf("v1:function:demo.caller:()" to 1)
        val jdk = sdk()
        val before = checkout("before", jdk, mapOf("demo/Save.kt" to TARGET, "demo/Use.kt" to CALLER))
        assertEquals(expected, before.holders(key, QueryExpansionScopeDocument.Workspace))
        removeCheckout("before")
        val after = checkout("after", jdk, mapOf("demo/Save.kt" to TARGET, "demo/moved/Later.kt" to CALLER))

        assertEquals(expected, after.holders(key, QueryExpansionScopeDocument.Workspace))
    }

    /** The number of calls of the target in each declaration, by key or by the reason that it has none. */
    private suspend fun NativeScopedTraceFixture.holders(
        target: String,
        scope: QueryExpansionScopeDocument,
    ): Map<String, Int> {
        val calls = callOwners(target, scope)
        val keys =
            rows(run(references(calls.distinct()))).associate { row ->
                row.ref.token to
                    when (val key = checkNotNull(row.key)) {
                        is QuerySymbolKeyDocument.Available -> key.value.value
                        is QuerySymbolKeyDocument.Unavailable -> key.reason.name
                    }
            }
        return calls.map(keys::getValue).groupingBy { it }.eachCount()
    }

    /** The exact reference of the declaration that holds each call of the target. */
    private suspend fun NativeScopedTraceFixture.callOwners(target: String, scope: QueryExpansionScopeDocument) =
        occurrences(references(target, scope))
            .filter { it.usage == CALL }
            .map { call ->
                when (val owner = call.ownership) {
                    is RelationReferenceOwnershipDocument.DeclarationOwned -> owner.declaration.selector
                    is RelationReferenceOwnershipDocument.LocalDeclarationOwned -> owner.enclosing.selector
                    is RelationReferenceOwnershipDocument.FileScoped,
                    is RelationReferenceOwnershipDocument.Unavailable -> error("No holder: $call")
                }
            }

    private fun references(owners: List<ProtocolText>) =
        QueryFromDocument.References(packetQueryList(owners.map { QueryReferenceDocument.ExactSymbol(it) }))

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
    ): List<Pair<String, RelationReferenceUsageDocument>> =
        occurrences(references(key, rule(generated = generated)))
            .sortedWith(compareBy({ it.occurrence.file.value }, { it.occurrence.range.startInclusive.value }))
            .map { it.occurrence.file.value.substringAfterLast('/') to it.usage }

    private suspend fun NativeScopedTraceFixture.occurrences(
        request: QueryRunRequest.Run
    ): List<RelationReferenceOccurrenceDocument> =
        (answer(request) as OperationOutcome.Complete).evidence.payload.items.values.map {
            (it as QueryResultItemDocument.ReferenceOccurrence).occurrence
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

private val HOLDERS =
    """
    package demo
    fun save(value: String) = 1
    fun top() = save("a")
    val initial = save("b")
    val computed: Int
        get() = save("c")
    fun around(): Int {
        fun local() = save("d")
        val anonymous = object { fun member() = save("e") }
        return local() + anonymous.member()
    }
    class Box {
        val held = save("f")
        fun member() = save("g")
    }
    """
        .trimIndent()

private val TARGET =
    """
    package demo
    fun save(value: String) = 1
    """
        .trimIndent()

private val CALLER =
    """
    package demo
    fun caller() = save("a")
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
