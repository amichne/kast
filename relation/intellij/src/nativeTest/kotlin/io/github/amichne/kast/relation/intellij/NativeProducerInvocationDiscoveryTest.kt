package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationProducer
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.ValueProducerSeedRead
import io.github.amichne.kast.relation.contract.ValueProducerSeedRequest
import io.github.amichne.kast.symbol.contract.SymbolSelector
import kotlinx.coroutines.runBlocking

class NativeProducerInvocationDiscoveryTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "producer-invocation-jdk"

    override fun runInDispatchThread() = false

    fun testTwoNestedQualifiedCallsIssueDistinctWholeInvocationSeeds() {
        checkDiscovery(
            "package proof\nfun target(value: Int) = value\n",
            "package consumer\n/* 🍋 */ fun caller() = proof.target(proof.target(1))\n",
            listOf("proof.target(proof.target(1))", "proof.target(1)"),
        )
    }

    fun testClassCallerSeedsUseTheSelectedConstructorOverload() {
        checkDiscovery(
            "package proof\nclass Box(val n: Int) { constructor(s: String) : this(s.length) }\n",
            "package consumer\nfun caller() = proof.Box(proof.Box(1).n.toString())\n",
            listOf("proof.Box(proof.Box(1).n.toString())", "proof.Box(1)"),
        )
    }

    private fun checkDiscovery(target: String, caller: String, calls: List<String>) {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture(target, caller)
        }
        runBlocking {
            val read = fixture.read(RelationMeaning.Callers)
            assertTrue("Expected both call sites: $read", read is RelationCompilation.Complete)
            val facts =
                (read as RelationCompilation.Complete).batch.facts.sortedBy { it.occurrence.range.startInclusive }
            assertEquals(2, facts.size)
            for ((fact, text) in facts.zip(calls)) {
                val producer = fact.producer as RelationProducer.Seedable
                val range = producer.invocation
                assertEquals(caller.indexOf(text), range.startInclusive)
                assertEquals(caller.indexOf(text) + text.length, range.endExclusive)
                val owner = fact.source as RelationEndpoint.Resolved
                val selection =
                    ValueProducerSeedRequest.create(
                            enclosing =
                                SymbolSelector.issue(
                                    lease = owner.lease,
                                    scope = owner.scope,
                                    evidence = owner.evidence,
                                    constraints = owner.constraints,
                                ),
                            anchor = range,
                            expectedCallable =
                                (producer.constructor as? RelationEndpoint.Resolved)?.selector()
                                    ?: (fact.target as RelationEndpoint.Subject).selector,
                            budget = fixture.request.budget,
                            boundary = RelationSearchBoundary.WORKSPACE_EXPANSION,
                        )
                        .nativeRefined()
                val seed =
                    IntellijValueFlowCompilerAdapter()
                        .seed(
                            project = project,
                            current = owner.lease,
                            request = selection,
                            model = fixture.model,
                        )
                assertTrue(
                    "Issued range must select its exact compiler call: $seed",
                    seed is ValueProducerSeedRead.Seeded,
                )
                assertEquals(range, (seed as ValueProducerSeedRead.Seeded).seed.site.range)
            }
        }
    }
}
