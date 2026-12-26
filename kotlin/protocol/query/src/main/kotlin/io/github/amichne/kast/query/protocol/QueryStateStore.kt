package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryExecutionContinuation
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.query.contract.QueryCheckpoint
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.protocol.QueryCheckpointExecution as CheckpointExecution
import io.github.amichne.kast.query.protocol.QueryProducerAcquisition as ProducerAcquisition
import io.github.amichne.kast.query.protocol.QueryStateEntry as Entry
import io.github.amichne.kast.query.protocol.QueryStateKey as Key
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import java.util.UUID

internal const val QUERY_ROW_REFERENCE_CHARGE_BYTES = 256L

/** One bounded project-owned lifetime for detached execution progress and immutable semantic rows. */
class QueryStateStore(
    private val capacity: Int = ReadLimitParameter.QUERY_CONTINUATION_ENTRIES.defaultValue,
    private val maximumBytes: Long = ReadLimitParameter.QUERY_CONTINUATION_BYTES.defaultValue.toLong(),
    private val clock: () -> Long = System::nanoTime,
    private val ttlMillis: Long = ReadLimitParameter.QUERY_CONTINUATION_TTL_MILLIS.defaultValue.toLong(),
    revocations: QueryContinuationRevocations = QueryContinuationRevocations(),
) {
    /** Reserves bounded replay space before native work and isolates ownership to one token. */
    @Synchronized
    internal fun acquireCheckpoint(
        token: QueryExecutionContinuation.Pipeline,
        lease: SemanticReadAuthority,
        maximumPageBytes: Long,
        invocation: QueryInvocationPublication? = null,
    ): QueryCheckpointAcquisition {
        val acquired =
            acquireContinuation(
                token = token,
                lease = lease,
                maximumPageBytes = maximumPageBytes,
                invocation = invocation,
            )
        val result = acquired.checkpointAcquisition()
        if (result == QueryCheckpointAcquisition.Unavailable && acquired is ProducerAcquisition.Acquired)
            releasePublication(acquired.claim)
        return result
    }

    @Synchronized
    fun acquireOutput(
        token: QueryExecutionContinuation.Output,
        lease: SemanticReadAuthority,
        maximumPageBytes: Long,
    ): QueryOutputAcquisition {
        val acquired = acquireContinuation(token, lease, maximumPageBytes)
        val result = acquired.outputAcquisition()
        if (result == QueryOutputAcquisition.Unavailable && acquired is ProducerAcquisition.Acquired)
            releasePublication(acquired.claim)
        return result
    }

    private fun acquireContinuation(
        token: QueryExecutionContinuation,
        lease: SemanticReadAuthority,
        maximumPageBytes: Long,
        invocation: QueryInvocationPublication? = null,
    ): ProducerAcquisition {
        val key = token.key()
        retention.continuationFailure(key = key, now = clock(), ttlMillis = ttlMillis, invocation = invocation)?.let {
            expire()
            return ProducerAcquisition.Rejected(it)
        }
        expire()
        val entry = entries[key] as? Entry.Producer ?: return ProducerAcquisition.Unavailable
        if (lifetime == Lifetime.RETIRED) return ProducerAcquisition.Unavailable
        return acquisition
            .acquireProducer(
                key = key,
                entry = entry,
                token = token,
                lease = lease,
                maximumPageBytes = maximumPageBytes,
                invocation = invocation,
            )
            .also { result ->
                if (result is ProducerAcquisition.Acquired || result is ProducerAcquisition.Published) retainedBytes()
            }
    }

    /** The immutable page and its retained successor become visible in one store transition. */
    @Synchronized
    fun commitPublication(
        claim: QueryExecutionClaim,
        page: QueryPublishedPage,
        charge: QueryPublicationPageCharge = QueryPublicationPageCharge.Reserved,
    ): QueryPublicationCommit {
        if (lifetime == Lifetime.RETIRED) return QueryPublicationCommit.Rejected(QueryPublicationFailure.OWNER_RETIRED)
        expire()
        val transition =
            when (val admitted = entries.admitPublication(claim, page, charge, transientClaims, clock(), ttlMillis)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return QueryPublicationCommit.Rejected(admitted.failure)
            }
        when (transition) {
            QueryPublicationTransition.Initial -> {
                entries.publishReachable(claim, page)
                transientClaims.remove(claim.identity)
            }
            QueryPublicationTransition.Replay -> transientClaims.remove(claim.identity)
            is QueryPublicationTransition.Producer -> {
                entries[transition.key] = transition.entry
                entries.publishReachable(claim, page)
            }
        }
        return QueryPublicationCommit.Committed
    }

    /** Only new children of a private attempt inherit its lifetime; reused public checkpoints keep public replay. */
    @Synchronized
    internal fun commitInvocationPublication(
        invocation: QueryInvocationPublication,
        claim: QueryExecutionClaim,
        page: QueryPublishedPage,
    ): QueryPublicationCommit =
        entries.commitInvocation(invocation, claim, retention) {
            commitPublication(claim, page)
        }

    /** Transfer the one escaping checkpoint to public replay and end every unexposed private lifetime. */
    @Synchronized
    internal fun finishInvocation(
        invocation: QueryInvocationPublication,
        retained: QueryExecutionContinuation.Pipeline?,
        publicationOwner: QueryExecutionClaim? = null,
    ) {
        val owner = publicationOwner?.takeIf(::owns)
        entries.finishInvocation(invocation, retained, owner, retention)
    }

    /** Cancellation and rejected publication revoke only resources allocated by this attempt. */
    @Synchronized fun releasePublication(claim: QueryExecutionClaim) = acquisition.releasePublication(claim)

    private fun owns(claim: QueryExecutionClaim): Boolean = entries.ownsPublication(claim, transientClaims)

    private var lifetime = Lifetime.ACTIVE
    private val entries = linkedMapOf<Key, Entry>()
    private val transientClaims = linkedMapOf<UUID, QueryExecutionClaim>()
    private var highWaterBytes = 0L
    private val retention = QueryStateRetention(entries, transientClaims, capacity, maximumBytes, revocations)
    private val acquisition = QueryStateAcquisition(entries, transientClaims, retention, maximumBytes, clock, ttlMillis)

    init {
        retention.trimRevocations()
    }

    @Synchronized
    internal fun acquireInitial(
        lease: SemanticReadAuthority,
        protectedResults: Set<QueryResultReference> = emptySet(),
        executionMode: io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument =
            io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument.BOUNDED,
        reservation: QueryInitialReservation = QueryInitialReservation.SEMANTIC_WORK,
    ): QueryInitialAcquisition {
        if (lifetime == Lifetime.RETIRED) return QueryInitialAcquisition.Unavailable
        expire()
        return acquisition.acquireInitial(lease, protectedResults, executionMode, reservation).also {
            if (it is QueryInitialAcquisition.Acquired) retainedBytes()
        }
    }

    @Synchronized
    fun retentionMeasurements(): QueryRetentionMeasurements =
        queryRetentionMeasurements(retainedBytes(), highWaterBytes, entries.size, retention.revocationCount())

    /** Actual store charges for the issued pages and successors of one automatic invocation. */
    @Synchronized
    internal fun invocationRetainedBytes(tokens: Set<QueryExecutionContinuation>): QueryRetentionByteCount {
        expire()
        val bytes = tokens.fold(0L) { total, token -> total.saturatedAdd(entries[token.key()]?.bytes ?: 0L) }
        return when (val measured = QueryRetentionByteCount.parse(bytes)) {
            is Refinement.Refined -> measured.value
            is Refinement.Rejected -> error("Retained invocation accounting became negative")
        }
    }

    @Synchronized
    fun issueCheckpoint(
        request: QueryRunRequest.Run,
        checkpoint: QueryCheckpoint,
        protectedResult: QueryResultReference? = null,
        publicationOwner: QueryExecutionClaim? = null,
    ): QueryCheckpointIssuance {
        if (lifetime == Lifetime.RETIRED || publicationOwner != null && !owns(publicationOwner))
            return QueryCheckpointIssuance.Unavailable
        expire()
        val normalized = request.copy(executionBudget = null)
        entries.checkpointFor(normalized, checkpoint, publicationOwner, clock(), ttlMillis)?.let {
            return QueryCheckpointIssuance.Issued(it)
        }
        val bytes = entryBytes(checkpoint.retainedBytes, normalized) ?: return QueryCheckpointIssuance.CapacityExceeded
        if (!normalized.runnerControlled() && !evictFor(bytes, protectedResult?.let(Key::Result)))
            return QueryCheckpointIssuance.CapacityExceeded
        val token = generatedPipelineContinuation()
        entries[Key.Checkpoint(token)] = Entry.Checkpoint(normalized, checkpoint, clock(), bytes, publicationOwner)
        retainedBytes()
        return QueryCheckpointIssuance.Issued(token)
    }

    /** Read-result may reuse existing progress, but cannot republish a retired producer checkpoint. */
    @Synchronized
    fun retainedCheckpoint(request: QueryRunRequest.Run, checkpoint: QueryCheckpoint): QueryCheckpointIssuance {
        if (lifetime == Lifetime.RETIRED) return QueryCheckpointIssuance.Unavailable
        expire()
        val normalized = request.copy(executionBudget = null)
        val token =
            entries.checkpointFor(normalized, checkpoint, null, clock(), ttlMillis)
                ?: return QueryCheckpointIssuance.Unavailable
        return QueryCheckpointIssuance.Issued(token)
    }

    @Synchronized
    fun restoreCheckpoint(
        token: QueryExecutionContinuation.Pipeline,
        lease: SemanticReadAuthority,
        publicationOwner: QueryExecutionClaim? = null,
    ): QueryCheckpointRestoration {
        expire()
        val entry = entries[Key.Checkpoint(token)] as? Entry.Checkpoint ?: return QueryCheckpointRestoration.Unavailable
        val staged = publicationOwner != null && owns(publicationOwner) && entry.owner === publicationOwner
        if (Key.Checkpoint(token) !in entries.liveDependencyClosure(clock(), ttlMillis) && !staged)
            return QueryCheckpointRestoration.Unavailable
        if (!entry.withinLifetime(clock(), ttlMillis)) return QueryCheckpointRestoration.Unavailable
        if (entry.execution != CheckpointExecution.Ready) return QueryCheckpointRestoration.Unavailable
        if (entry.lease != lease) return QueryCheckpointRestoration.Mismatch
        return QueryCheckpointRestoration.Restored(entry.request, entry.checkpoint)
    }

    @Synchronized
    fun issueResult(
        request: QueryRunRequest.Run,
        result: QueryRetainedResult,
        protectedCheckpoint: QueryExecutionContinuation.Pipeline? = null,
        publicationOwner: QueryExecutionClaim? = null,
    ): QueryResultIssuance {
        if (lifetime == Lifetime.RETIRED || publicationOwner != null && !owns(publicationOwner))
            return QueryResultIssuance.Unavailable
        expire()
        val normalized = request.copy(executionBudget = null)
        val rowCount = result.rowCount
        val rowBytes = rowCount.toLong().saturatedMultiply(QUERY_ROW_REFERENCE_CHARGE_BYTES)
        val bytes =
            entryBytes(result.retainedBytes.saturatedAdd(rowBytes), normalized)
                ?: return QueryResultIssuance.CapacityExceeded
        if (!normalized.runnerControlled() && !evictFor(bytes, protectedCheckpoint?.let(Key::Checkpoint)))
            return QueryResultIssuance.CapacityExceeded
        val reference =
            when (val parsed = QueryResultReference.parse("result:v1:" + UUID.randomUUID())) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> error("A generated result reference must satisfy its syntax")
            }
        val rowIds = java.util.Collections.unmodifiableList(List(rowCount) { generatedRowReference() })
        entries[Key.Result(reference)] = Entry.Result(normalized, result, rowIds, clock(), bytes, publicationOwner)
        retainedBytes()
        return QueryResultIssuance.Issued(reference, rowIds)
    }

    @Synchronized
    fun restoreResult(
        reference: QueryResultReference,
        lease: SemanticReadAuthority,
        publicationOwner: QueryExecutionClaim? = null,
    ): QueryResultRestoration {
        expire()
        val key = Key.Result(reference)
        val entry = entries[key] as? Entry.Result ?: return QueryResultRestoration.Unavailable
        if (entry.owner != null) return QueryResultRestoration.Unavailable
        if (!entries.inputAvailable(key, publicationOwner, transientClaims, clock(), ttlMillis))
            return QueryResultRestoration.Unavailable
        if (entry.lease != lease) return QueryResultRestoration.StaleBasis
        return QueryResultRestoration.Restored(entry.request, entry.result, entry.rowIds)
    }

    @Synchronized
    fun clear() {
        retention.clear()
    }

    @Synchronized
    fun retire(cause: QueryStateRetirement = QueryStateRetirement.OWNER_RETIRED) {
        lifetime = Lifetime.RETIRED
        retention.retire(cause)
    }

    @Synchronized
    fun issueOutput(
        request: QueryRunRequest,
        lease: SemanticReadAuthority,
        page: QueryPublishedPage,
        owner: QueryExecutionClaim,
        encodedBytes: QueryRetentionByteCount,
    ): QueryOutputIssuance {
        if (owner.origin is QueryExecutionOrigin.Replay) return QueryOutputIssuance.PublishedPageImmutable
        if (lifetime == Lifetime.RETIRED || !owns(owner)) return QueryOutputIssuance.Unavailable
        expire()
        val producerToken = (owner.origin as? QueryExecutionOrigin.Producer)?.token
        val parent = (producerToken?.key()?.let(entries::get) as? Entry.Output)?.page
        if (parent != null && page.presentationUnitCount() >= parent.presentationUnitCount())
            return QueryOutputIssuance.NonAdvancing
        val normalized = request.normalized()
        entries.outputFor(normalized, lease, page, owner, clock(), ttlMillis)?.let {
            return QueryOutputIssuance.Issued(it)
        }
        val bytes = encodedBytes.value.saturatedMultiply(4L).saturatedAdd(normalized.accountedRequestBytes())
        if (!normalized.runnerControlled() && (bytes > maximumBytes || !evictFor(bytes, page.dependencies()))) {
            return QueryOutputIssuance.CapacityExceeded
        }
        val token =
            QueryExecutionContinuation.Output.parse("query-output:v1:" + UUID.randomUUID()).let {
                (it as Refinement.Refined).value
            }
        entries[Key.Output(token)] = Entry.Output(normalized, page, lease, clock(), bytes, owner)
        retainedBytes()
        return QueryOutputIssuance.Issued(token)
    }

    private fun entryBytes(payloadBytes: Long, request: QueryRunRequest.Run): Long? =
        request.accountedEntryBytes(payloadBytes, capacity, maximumBytes)

    private fun evictFor(bytes: Long, protected: Key?): Boolean = evictFor(bytes, setOfNotNull(protected))

    private fun evictFor(bytes: Long, protected: Set<Key>): Boolean = retention.evictFor(bytes, protected)

    @IgnorableReturnValue
    private fun retainedBytes(): Long {
        val total = retention.retainedBytes()
        highWaterBytes = maxOf(highWaterBytes, total)
        return total
    }

    /** Invoked only under this store's monitor; lifecycle helpers carry no independent storage or lock. */
    private fun expire() = retention.expire(clock(), ttlMillis)
}

private enum class Lifetime {
    ACTIVE,
    RETIRED,
}
