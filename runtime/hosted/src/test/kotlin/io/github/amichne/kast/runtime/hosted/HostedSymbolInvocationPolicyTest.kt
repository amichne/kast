package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadPublicationFixture
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HostedSymbolInvocationPolicyTest {
    @Test
    fun `invocation retention uses the store quota independently of each checkpoint`() {
        assertQuotas(ReadLimits.Default, checkpoint = 33_554_432L, invocation = 134_217_728L)
    }

    @Test
    fun `a configured store quota governs the invocation without enlarging checkpoints`() {
        val limits =
            ReadLimits.resolve(
                    mapOf(
                        "KAST_READ_QUERY_CHECKPOINT_BYTES" to "4096",
                        "KAST_READ_QUERY_CONTINUATION_BYTES" to "16384",
                    )
                )
                .refined()
        assertQuotas(limits, checkpoint = 4096L, invocation = 16384L)
    }

    @Test
    fun `equal operator quotas do not grant extra invocation storage`() {
        val limits =
            ReadLimits.resolve(
                    mapOf(
                        "KAST_READ_QUERY_CHECKPOINT_BYTES" to "4096",
                        "KAST_READ_QUERY_CONTINUATION_BYTES" to "4096",
                    )
                )
                .refined()
        assertQuotas(limits, checkpoint = 4096L, invocation = 4096L)
    }

    private fun assertQuotas(limits: ReadLimits, checkpoint: Long, invocation: Long) {
        val fixture = HostedReadPublicationFixture(limits)
        val context = fixture.context
        val budgets = HostedSemanticBudgets(limits, context.executionBudget)
        val policy = hostedSymbolInvocationPolicy(context, EmptyCoroutineContext)
        assertEquals(checkpoint, budgets.hostedQueryBudget.checkpointBytes.value)
        assertEquals(invocation, policy.retainedBytes.value)
        assertEquals(limits[ReadLimitParameter.QUERY_CONTINUATION_BYTES].value.toLong(), policy.retainedBytes.value)
        assertEquals(minOf(100, context.executionBudget.results.effective.value), policy.previewRows.value)
        assertEquals(
            minOf(32_768L, context.executionBudget.returnedBytes.effective.value),
            policy.previewBytesLimit.value,
        )
        fixture.discard()
    }

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid quota fixture: $failure")
        }
}

class HostedFirstPageAllowanceTest {
    private fun admitted(results: Int?, bytes: Long?) =
        io.github.amichne.kast.kernel.AdmittedExecutionBudget.admit(
            io.github.amichne.kast.kernel.RequestedExecutionBudget.RunnerControlled(
                results =
                    results?.let {
                        io.github.amichne.kast.kernel.ExecutionAllowance.Requested(limit(it))
                    } ?: io.github.amichne.kast.kernel.ExecutionAllowance.Default,
                returnedBytes =
                    bytes?.let {
                        io.github.amichne.kast.kernel.ExecutionAllowance.Requested(byteLimit(it))
                    } ?: io.github.amichne.kast.kernel.ExecutionAllowance.Default,
            ),
            defaultResults = limit(128),
            defaultBytes = byteLimit(49_152),
            ceilingResults = limit(Int.MAX_VALUE - 1),
            ceilingBytes = byteLimit(64_000_000),
            capacityResults = limit(Int.MAX_VALUE - 1),
            capacityBytes = byteLimit(64_000_000),
        )

    @Test
    fun `a default request keeps the short first page`() {
        val budget = admitted(results = null, bytes = null)
        assertEquals(100L, budget.results.firstPageAllowance(100L) { it.value.toLong() })
        assertEquals(32_768L, budget.returnedBytes.firstPageAllowance(32_768L) { it.value })
    }

    @Test
    fun `a named allowance governs the first page`() {
        val budget = admitted(results = 5_000, bytes = 16_000_000)
        assertEquals(5_000L, budget.results.firstPageAllowance(100L) { it.value.toLong() })
        assertEquals(16_000_000L, budget.returnedBytes.firstPageAllowance(32_768L) { it.value })
    }

    @Test
    fun `a named allowance below the default cap stays the caller's`() {
        val budget = admitted(results = 7, bytes = 4_096)
        assertEquals(7L, budget.results.firstPageAllowance(100L) { it.value.toLong() })
        assertEquals(4_096L, budget.returnedBytes.firstPageAllowance(32_768L) { it.value })
    }

    private fun limit(value: Int) =
        (io.github.amichne.kast.kernel.ResultLimit.parse(value) as Refinement.Refined).value

    private fun byteLimit(value: Long) =
        (io.github.amichne.kast.kernel.ReturnedByteLimit.parse(value) as Refinement.Refined).value
}
