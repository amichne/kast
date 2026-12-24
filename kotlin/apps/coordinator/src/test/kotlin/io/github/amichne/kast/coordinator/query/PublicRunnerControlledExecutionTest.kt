package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.RequestedExecutionBudget
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryExecutionContinuation
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.requestedExecutionBudget
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class PublicRunnerControlledExecutionTest {
    @Test
    fun `a run has no semantic quotas and keeps its timeout`() {
        val source = references()
        val run = admittedRun(PublicToolRunAction(source, terminalStep = PublicToolEmit()))
        assertEquals(QueryExecutionModeDocument.RUNNER_CONTROLLED, run.executionMode)
        assertInstanceOf(RequestedExecutionBudget.RunnerControlled::class.java, run.requestedExecutionBudget())
        val timed =
            admittedRun(
                PublicToolRunAction(
                    source,
                    terminalStep = PublicToolEmit(),
                    executionBudget = PublicToolRunExecutionBudget(maxElapsedMs = 60001),
                )
            )
        val budget = timed.requestedExecutionBudget() as RequestedExecutionBudget.RunnerControlled
        assertEquals(60001L, budget.timeout?.value)
    }

    @Test
    fun `a run cannot select an execution mode or a work allowance`() {
        val source = references()
        val modes =
            listOf("BOUNDED", "RUNNER_CONTROLLED").map { Json.encodeToJsonElement(ModeInput(ModeRun(source, it))) }
        val work = Json.encodeToJsonElement(ModeInput(WorkRun(source, PublicToolExecutionBudget(maxWorkUnits = 1))))
        for (input in modes + work) {
            val admission = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, input)
            val rejection = assertInstanceOf(Refinement.Rejected::class.java, admission)
            assertEquals(PublicToolInputFailure.SchemaRejected, rejection.failure)
        }
    }

    private fun references(): PublicToolReferenceSource {
        val reference = (ProtocolText.parse("exact:v2:opaque") as Refinement.Refined).value
        return PublicToolReferenceSource((BoundedProtocolList.create(listOf(reference)) as Refinement.Refined).value)
    }

    private fun admittedRun(action: PublicToolRunAction): QueryRunRequest.Run {
        val input = Json.encodeToJsonElement(PublicToolQuerySymbols(action))
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, input) as Refinement.Refined
        return (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
    }

    @Test
    fun `an output resume cannot select semantic execution`() {
        val continuation =
            (QueryExecutionContinuation.Output.parse("query-output:v1:00000000-0000-0000-0000-000000000000")
                    as Refinement.Refined)
                .value
        assertInstanceOf(
            Refinement.Refined::class.java,
            PublicToolContract.admit(
                PublicToolIdentity.QUERY_SYMBOLS,
                Json.encodeToJsonElement(PublicToolQuerySymbols(PublicToolResumeAction(continuation))),
            ),
        )
        assertInstanceOf(
            Refinement.Rejected::class.java,
            PublicToolContract.admit(
                PublicToolIdentity.QUERY_SYMBOLS,
                Json.encodeToJsonElement(ModeInput(InvalidModeResume(continuation))),
            ),
        )
    }
}

@Serializable private data class ModeInput<Action>(val request: Action)

/** Removed controls: a request that still names an execution mode must reject. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class ModeRun(
    val source: PublicToolSource,
    @SerialName("execution_mode") val executionMode: String,
    @EncodeDefault @SerialName("terminal_step") val terminalStep: PublicToolTerminalStep = PublicToolEmit(),
    @EncodeDefault val type: String = "RUN",
)

/** The budget of another action, whose work allowance a run does not have. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class WorkRun(
    val source: PublicToolSource,
    @SerialName("execution_budget") val executionBudget: PublicToolExecutionBudget,
    @EncodeDefault @SerialName("terminal_step") val terminalStep: PublicToolTerminalStep = PublicToolEmit(),
    @EncodeDefault val type: String = "RUN",
)

/** Deliberately incompatible action tests that output presentation cannot select semantic execution. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class InvalidModeResume(
    val continuation: QueryExecutionContinuation.Output,
    @EncodeDefault
    @SerialName("execution_mode")
    val executionMode: QueryExecutionModeDocument = QueryExecutionModeDocument.RUNNER_CONTROLLED,
    @EncodeDefault val type: String = "RESUME",
)
