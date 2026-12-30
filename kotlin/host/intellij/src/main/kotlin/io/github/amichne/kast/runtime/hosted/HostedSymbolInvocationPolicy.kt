package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.AdmittedExecutionLimit
import io.github.amichne.kast.kernel.ExecutionAllowance
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.protocol.contract.ExecutionBudgetReport
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.protocol.QueryInlinePresentation
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.isActive

private const val SYMBOL_PREVIEW_ROWS = 100L
private const val SYMBOL_PREVIEW_BYTES = 32_768L

/**
 * The first page of a default request stays short; a caller that names a row or byte allowance receives that allowance,
 * within the protocol's item ceiling, so a large answer needs no extra page reads.
 */
internal fun <Value> AdmittedExecutionLimit<Value>.firstPageAllowance(
    defaultCap: Long,
    measure: (Value) -> Long,
): Long =
    when (requested) {
        ExecutionAllowance.Default -> minOf(defaultCap, measure(effective))
        is ExecutionAllowance.Requested -> measure(effective)
    }

/** One admitted read allowance and its caller's cancellation capability govern internal pages. */
internal fun hostedSymbolInvocationPolicy(
    context: HostedSemanticReadContext,
    caller: CoroutineContext,
): QueryInvocationPolicy =
    QueryInvocationPolicy(
        previewRows =
            provenInvocationBound(
                ResultLimit.parse(
                    minOf(
                            context.executionBudget.results.firstPageAllowance(SYMBOL_PREVIEW_ROWS) {
                                it.value.toLong()
                            },
                            MAX_PROTOCOL_ITEMS.toLong(),
                        )
                        .toInt()
                )
            ),
        previewBytesLimit =
            provenInvocationBound(
                QueryByteLimit.parse(
                    context.executionBudget.returnedBytes.firstPageAllowance(SYMBOL_PREVIEW_BYTES) { it.value }
                )
            ),
        retainedBytes =
            provenInvocationBound(
                QueryByteLimit.parse(context.limits[ReadLimitParameter.QUERY_CONTINUATION_BYTES].value.toLong())
            ),
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
        deferRow = ::deferredRowSummary,
        cancelled = { !caller.isActive },
        inlinePresentation = { outcome ->
            hostedInlineQueryPresentation(
                outcome
                    .withQueryDiagnosticIdentity(context.readTrace)
                    .withQueryBudget(ExecutionBudgetReport.from(context.executionBudget)),
                context.limits,
                context.executionBudget.returnedBytes.effective,
            )
        },
    )

/** Inline admission measures the original full envelope before presentation fitting can change its payload. */
internal fun hostedInlineQueryPresentation(
    outcome: HostedQueryOutcome,
    limits: ReadLimits,
    maximumBytes: ReturnedByteLimit,
): QueryInlinePresentation =
    when (HostedResponse.Canonical.encode(CanonicalOperationWireBindings.queryRun, outcome, limits, maximumBytes)) {
        is HostedResponse.Canonical<*, *, *> -> QueryInlinePresentation.FITS
        is HostedResponse.Oversized -> QueryInlinePresentation.RETENTION_REQUIRED
        is HostedResponse.EncodingRejected,
        is HostedResponse.Completed,
        is HostedResponse.Rejected,
        is HostedResponse.ModelRefreshRequired,
        is HostedResponse.ChangeRejected,
        is HostedResponse.ReadRejected -> QueryInlinePresentation.INVALID
    }

private fun <T, F> provenInvocationBound(value: Refinement<T, F>): T =
    when (value) {
        is Refinement.Refined -> value.value
        is Refinement.Rejected -> error("Admitted invocation bound was lost: ${value.failure}")
    }
