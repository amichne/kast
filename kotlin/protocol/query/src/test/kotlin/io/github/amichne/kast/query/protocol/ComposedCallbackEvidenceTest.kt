package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.WeakestCallbackEvidenceDocument
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackDependencyContractProvenance
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DependencyClassDigest
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** An answer that is built from other answers is no stronger than the weakest callback evidence of all its inputs. */
internal class ComposedCallbackEvidenceTest : CompleteOnlyCallbackQueryCase() {
    private val nothing = QueryResult(QueryRows.Symbols.of(listOf(row)), emptyList())
    private val scanned = nothing.copy(relationObservations = listOf(observation(true)))
    private val asserted = nothing.copy(relationObservations = listOf(observation(true, flow = ::assertedFlow)))

    @Test
    fun `an answer states the weakest class of its own evidence and a read of the result keeps it`() = runTest {
        val protocol = protocol(QueryStateStore(), asserted)
        val answer = execute(protocol, request.copy(retention = QueryRetentionModeDocument.RETAIN))
        assertEquals(weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT), answer.question.proofModel)
        val read =
            protocol.executePage(
                QueryRunRequest.ReadResult.symbols(answer.reference(), output = output),
                fixture.authority,
                budget,
            )
        assertEquals(
            weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT),
            read.complete().question.proofModel,
        )
    }

    @Test
    fun `a walk states the weakest class of its callback evidence`() = runTest {
        val walk =
            nothing.copy(
                walkObservations =
                    listOf(walkObservation(observation(true, flow = ::assertedFlow).callbackObservations.single()))
            )
        assertEquals(
            weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT),
            execute(protocol(QueryStateStore(), walk), request).question.proofModel,
        )
    }

    @Test
    fun `each consumer of a retained answer is as weak as the weaker input`() = runTest {
        for ((name, consumer) in consumers) {
            val cases =
                listOf(
                    Triple(nothing, nothing, QueryProofModelDocument()),
                    Triple(scanned, nothing, weakest(CallbackEvidenceClassDocument.SCANNED_BODY)),
                    Triple(asserted, scanned, weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT)),
                    Triple(scanned, asserted, weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT)),
                )
            for ((retained, own, expected) in cases) {
                val state = QueryStateStore()
                val source =
                    execute(protocol(state, retained), request.copy(retention = QueryRetentionModeDocument.RETAIN))
                        .reference()
                val answer = execute(protocol(state, own), consumer(QueryFromDocument.Result(source)))
                assertEquals(expected, answer.question.proofModel, name)
            }
        }
    }

    /** The class survives a second retained generation, although no input of the last answer used a callback itself. */
    @Test
    fun `a chain of retained answers keeps the weakest class of its first input`() = runTest {
        val state = QueryStateStore()
        val retain = request.copy(retention = QueryRetentionModeDocument.RETAIN)
        val first = execute(protocol(state, asserted), retain).reference()
        val second = execute(protocol(state, nothing), retain.copy(from = QueryFromDocument.Result(first))).reference()
        val third = execute(protocol(state, nothing), request.copy(from = QueryFromDocument.Result(second)))
        assertEquals(weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT), third.question.proofModel)
    }

    private val consumers: Map<String, (QueryFromDocument.Result) -> QueryRunRequest.Run> =
        mapOf(
            "from" to { source -> request.copy(from = source) },
            "union" to { source -> request.copy(steps = bounded(listOf(QueryStepDocument.Union(source)))) },
            "intersect" to { source -> request.copy(steps = bounded(listOf(QueryStepDocument.Intersect(source)))) },
            "difference" to { source -> request.copy(steps = bounded(listOf(QueryStepDocument.Difference(source)))) },
            "concat" to { source -> request.copy(steps = bounded(listOf(QueryStepDocument.Concat(source)))) },
            "semi-join" to { source -> request.join(QueryJoinModeDocument.Semi, source) },
            "anti-join" to { source -> request.join(QueryJoinModeDocument.Anti, source) },
        )

    private fun QueryRunRequest.Run.join(
        mode: QueryJoinModeDocument,
        right: QueryFromDocument.Result,
    ): QueryRunRequest.Run = copy(steps = bounded(listOf(QueryStepDocument.Join(mode, right))))

    private fun protocol(state: QueryStateStore, result: QueryResult) =
        CanonicalQueryProtocol(
            Script(listOf(listOf(row))) { _, _ -> result }.operations,
            fixture.references,
            state,
        )

    private suspend fun execute(protocol: CanonicalQueryProtocol, run: QueryRunRequest.Run) =
        protocol
            .execute(
                request = run,
                lease = fixture.authority,
                budget = budget,
                policy = policy(1, retainedBytes = 128_000_000),
            )
            .complete()

    private fun QueryPublishedPage.complete(): QueryRunResult =
        when (this) {
            is OperationOutcome.Complete -> evidence.payload
            is OperationOutcome.Qualified -> error("Expected a complete answer, received $this")
            is OperationOutcome.Rejected -> error("Expected a complete answer, received $this")
        }

    private fun QueryRunResult.reference(): QueryResultReference =
        when (val retained = retention) {
            is QueryResultRetention.Retained -> retained.reference
            QueryResultRetention.NotRequested -> error("The answer was not retained")
        }

    private fun weakest(evidence: CallbackEvidenceClassDocument) =
        QueryProofModelDocument(weakestCallbackEvidence = WeakestCallbackEvidenceDocument.Weakest(evidence))

    /** The library binary of `wrapper` declares `callsInPlace` for its parameter, which is not inline. */
    private fun assertedFlow(): CallbackInvocationFlowRead {
        val source = assertInstanceOf(CallbackInvocationFlowRead.Observed::class.java, boundFlow()).flow
        val contract =
            CallbackDependencyContract.fromCompiler(
                    basis = fixture.authority.identity,
                    occurrence = occurrence(0, 5),
                    owner =
                        RelationCallableBody.Named.fromCompiler(
                                CompilerGroundedSymbolEvidence.fromSelector(fixture.selector)
                            )
                            .refined(),
                    target = libraryWrapperEvidence(),
                    position = ValueArgumentPosition.parse(0).refined(),
                    classDigest = DependencyClassDigest.parse("d".repeat(64)).refined(),
                    provenance = CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                    invocationKind = CallbackDependencyInvocationKind.EXACTLY_ONCE,
                )
                .refined()
        return CallbackInvocationFlowRead.Observed(
            CallbackInvocationFlow.fromCompiler(
                    basis = fixture.authority.identity,
                    body = source.body,
                    binding = CallbackBindingEvidence.DependencyContract(contract),
                    invocations = emptyList(),
                    obligations = emptySet(),
                    scan = CallbackInvocationScan.EXHAUSTIVE,
                )
                .refined()
        )
    }
}
