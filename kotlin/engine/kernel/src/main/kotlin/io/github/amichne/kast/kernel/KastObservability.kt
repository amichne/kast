package io.github.amichne.kast.kernel

/** Stable, bounded span identities for the first instrumented orchestration surfaces. */
enum class KastSpanName(val wireName: String) {
    RELATION_READ("kast.relation.read"),
    SYMBOL_DISCOVERY("kast.symbol.discovery"),
}

/** Low-cardinality terminal failure families; request values can never enter this type. */
enum class KastSpanFailure {
    RELATION_WORKSPACE_NOT_READY,
    RELATION_WORKSPACE_MOVED,
    RELATION_QUERY_REJECTED,
    RELATION_COMPILER_FAILED,
    SYMBOL_WORKSPACE_NOT_READY,
    SYMBOL_STALE_GENERATION,
    SYMBOL_QUERY_REJECTED,
}

enum class KastSpanCountFailure {
    NEGATIVE
}

/** A trace count proven non-negative before it may become an attribute. */
@JvmInline
value class KastSpanCount private constructor(val value: Long) {
    companion object {
        fun parse(raw: Long): Refinement<KastSpanCount, KastSpanCountFailure> =
            if (raw < 0L) {
                Refinement.Rejected(KastSpanCountFailure.NEGATIVE)
            } else {
                Refinement.Refined(KastSpanCount(raw))
            }
    }
}

/** Bounded measurements intentionally retained on spans, never as metric dimensions. */
sealed interface KastSpanMeasurement {

    data class RecordCount(val count: KastSpanCount) : KastSpanMeasurement

    data class WorkUnitCount(val count: KastSpanCount) : KastSpanMeasurement
}

/** Expected terminal classification. Rejection remains ordinary span data, not an exception. */
sealed interface KastSpanCompletion {
    data object Complete : KastSpanCompletion

    data object Qualified : KastSpanCompletion

    data class Rejected(val failure: KastSpanFailure) : KastSpanCompletion
}

/** One total terminal observation with an optional bounded measurement set. */
data class KastSpanObservation(
    val completion: KastSpanCompletion,
    val measurements: Set<KastSpanMeasurement> = emptySet(),
)

/** One active trace span whose children retain explicit parentage across coroutine suspension. */
interface KastTraceSpan {
    suspend fun <Value> child(
        name: KastSpanName,
        operation: suspend (KastTraceSpan) -> Value,
    ): Value

    fun observe(observation: KastSpanObservation)
}

/** Host-neutral trace boundary. OpenTelemetry types are confined to the runtime adapter. */
interface KastObservability {
    suspend fun <Value> inSpan(
        name: KastSpanName,
        operation: suspend (KastTraceSpan) -> Value,
    ): Value

    data object Disabled : KastObservability {
        override suspend fun <Value> inSpan(
            name: KastSpanName,
            operation: suspend (KastTraceSpan) -> Value,
        ): Value = operation(DisabledSpan)
    }
}

private data object DisabledSpan : KastTraceSpan {
    override suspend fun <Value> child(
        name: KastSpanName,
        operation: suspend (KastTraceSpan) -> Value,
    ): Value = operation(this)

    override fun observe(observation: KastSpanObservation) = Unit
}
