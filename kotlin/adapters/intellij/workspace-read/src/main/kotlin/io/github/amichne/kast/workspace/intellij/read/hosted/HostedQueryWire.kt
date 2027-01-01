@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.workspace.intellij.read.ExistingProjectAdmissionFailure
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** Detached transport projection. Encoding may only run after the service has released its reads. */
object HostedQueryWire {
    fun encode(result: HostedQueryResult): String =
        when (result) {
            is HostedQueryResult.Rejected ->
                hostedFailureJson.encodeToString(
                    HostedQueryRejectionDocument(
                        failure = result.failure.code(),
                        detail = result.failure.detail(),
                        stage = result.stage.name,
                        recovery = result.failure.recovery(result.stage),
                        executionBudget = result.executionBudget,
                    )
                )
        }
}

@Serializable
data class HostedQueryRejectionDocument(
    val failure: String,
    /** The schema-defined diagnostic union is a string, typed object, or finite enum list. */
    val detail: JsonElement,
    val stage: String,
    val recovery: HostedReadRecovery,
    val schemaVersion: Int = 1,
    val outcome: String = "rejected",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence =
        io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent,
)

internal fun HostedQueryFailure.code(): String =
    when (this) {
        is HostedQueryFailure.Configuration -> "CONFIGURATION_REJECTED"
        HostedQueryFailure.RETIRED -> "RETIRED"
        HostedQueryFailure.WRONG_ENDPOINT -> "WRONG_ENDPOINT"
        HostedQueryFailure.WRONG_PROJECT -> "WRONG_PROJECT"
        HostedQueryFailure.BUSY -> "BUSY"
        is HostedQueryFailure.ReaderWaitExpired -> "READER_WAIT_EXPIRED"
        HostedQueryFailure.STALE_REQUEST -> "STALE_REQUEST"
        HostedQueryFailure.PROJECT_UNAVAILABLE -> "PROJECT_UNAVAILABLE"
        HostedQueryFailure.INDEXING -> "INDEXING"
        HostedQueryFailure.WRONG_THREAD -> "WRONG_THREAD"
        HostedQueryFailure.DIRTY_DOCUMENTS -> "DIRTY_DOCUMENTS"
        HostedQueryFailure.UNCOMMITTED_DOCUMENTS -> "UNCOMMITTED_DOCUMENTS"
        HostedQueryFailure.MODEL_MOVED -> "MODEL_MOVED"
        HostedQueryFailure.RESULT_LIMIT_EXCEEDED -> "RESULT_LIMIT_EXCEEDED"
        HostedQueryFailure.READ_PREEMPTED -> "READ_PREEMPTED"
        HostedQueryFailure.CANCELLED -> "CANCELLED"
        HostedQueryFailure.BUDGET_EXCEEDED,
        HostedQueryFailure.CALLER_TIMEOUT -> "BUDGET_EXCEEDED"
        is HostedQueryFailure.Platform -> "PLATFORM_FAILURE"
        is HostedQueryFailure.Publication -> "PUBLICATION_REJECTED"
        is HostedQueryFailure.ProjectAdmission -> "PROJECT_ADMISSION_REJECTED"
        is HostedQueryFailure.ReadEpoch -> "READ_EPOCH_REJECTED"
        is HostedQueryFailure.Freshness -> "FRESHNESS_REJECTED"
        is HostedQueryFailure.LiveAuthority -> "LIVE_AUTHORITY_REJECTED"
        is HostedQueryFailure.NamedSourceScope -> "NAMED_SOURCE_SCOPE_REJECTED"
    }

/** Closed, bounded diagnostic data; never exception text or compiler/source objects. */
internal fun HostedQueryFailure.detail(): JsonElement =
    when (this) {
        HostedQueryFailure.CALLER_TIMEOUT -> Json.encodeToJsonElement(CauseDetail("CALLER_TIMEOUT"))
        is HostedQueryFailure.ReaderWaitExpired ->
            Json.encodeToJsonElement(ReaderHoldersDetail(holders.traced.map { it.toString() }, holders.untraced))
        is HostedQueryFailure.Configuration ->
            when (val failure = cause) {
                io.github.amichne.kast.kernel.ReadLimitFailure.UnknownParameter ->
                    Json.encodeToJsonElement(CauseDetail("UNKNOWN_PARAMETER"))
                is io.github.amichne.kast.kernel.ReadLimitFailure.InvalidValue ->
                    Json.encodeToJsonElement(ParameterDetail(failure.kind.name, failure.parameter.environmentKey))
                is io.github.amichne.kast.kernel.ReadLimitFailure.InconsistentBounds ->
                    Json.encodeToJsonElement(
                        BoundsDetail("INCONSISTENT_BOUNDS", failure.inner.environmentKey, failure.outer.environmentKey)
                    )
            }
        is HostedQueryFailure.Platform -> Json.encodeToJsonElement(CauseDetail(cause.name))
        is HostedQueryFailure.Publication -> Json.encodeToJsonElement(PublicationFailureDetail(cause))
        is HostedQueryFailure.ProjectAdmission -> cause.detail()
        // These closed causes contain only repository-owned enum/object variants, never platform data.
        is HostedQueryFailure.ReadEpoch -> cause.wireCause()
        is HostedQueryFailure.Freshness -> cause.wireCause()
        is HostedQueryFailure.LiveAuthority -> Json.encodeToJsonElement(cause.name)
        is HostedQueryFailure.NamedSourceScope -> cause.wireCause()
        HostedQueryFailure.RETIRED,
        HostedQueryFailure.WRONG_ENDPOINT,
        HostedQueryFailure.WRONG_PROJECT,
        HostedQueryFailure.BUSY,
        HostedQueryFailure.STALE_REQUEST,
        HostedQueryFailure.PROJECT_UNAVAILABLE,
        HostedQueryFailure.INDEXING,
        HostedQueryFailure.WRONG_THREAD,
        HostedQueryFailure.DIRTY_DOCUMENTS,
        HostedQueryFailure.UNCOMMITTED_DOCUMENTS,
        HostedQueryFailure.MODEL_MOVED,
        HostedQueryFailure.RESULT_LIMIT_EXCEEDED,
        HostedQueryFailure.READ_PREEMPTED,
        HostedQueryFailure.CANCELLED,
        HostedQueryFailure.BUDGET_EXCEEDED -> Json.encodeToJsonElement(EmptyDetail())
    }

private fun ExistingProjectAdmissionFailure.detail(): JsonElement =
    when (val failure = this) {
        ExistingProjectAdmissionFailure.ProjectDisposed -> Json.encodeToJsonElement("PROJECT_DISPOSED")
        ExistingProjectAdmissionFailure.ProjectNotOpen -> Json.encodeToJsonElement("PROJECT_NOT_OPEN")
        ExistingProjectAdmissionFailure.ProjectNotInitialized -> Json.encodeToJsonElement("PROJECT_NOT_INITIALIZED")
        ExistingProjectAdmissionFailure.ProjectRootUnavailable -> Json.encodeToJsonElement("PROJECT_ROOT_UNAVAILABLE")
        ExistingProjectAdmissionFailure.ProjectRootMismatch -> Json.encodeToJsonElement("PROJECT_ROOT_MISMATCH")
        ExistingProjectAdmissionFailure.GradleModelUnavailable -> Json.encodeToJsonElement("GRADLE_MODEL_UNAVAILABLE")
        ExistingProjectAdmissionFailure.GradleModelIncomplete -> Json.encodeToJsonElement("GRADLE_MODEL_INCOMPLETE")
        ExistingProjectAdmissionFailure.DumbMode -> Json.encodeToJsonElement("DUMB_MODE")
        ExistingProjectAdmissionFailure.K2Unavailable -> Json.encodeToJsonElement("K2_UNAVAILABLE")
        ExistingProjectAdmissionFailure.HostIdentityUnavailable -> Json.encodeToJsonElement("HOST_IDENTITY_UNAVAILABLE")
        ExistingProjectAdmissionFailure.RetainedAuthorityMismatch ->
            Json.encodeToJsonElement("RETAINED_AUTHORITY_MISMATCH")
        is ExistingProjectAdmissionFailure.HostIncompatible ->
            Json.encodeToJsonElement(
                CompatibilityDetail(
                    stage = "HOST_COMPATIBILITY",
                    field =
                        when (val cause = failure.cause) {
                            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure.Malformed ->
                                cause.field.name
                            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure.Mismatch ->
                                cause.mismatch.field.name
                            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure.UnknownCapability,
                            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure.UnsupportedCapability,
                            is io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure.DuplicateCapability ->
                                "CAPABILITIES"
                        },
                )
            )
        is ExistingProjectAdmissionFailure.ObservationFailed ->
            Json.encodeToJsonElement(StageDetail(failure.stage.name))
    }

private fun io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.wireCause(): JsonElement =
    when (this) {
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.WrongThread ->
            Json.encodeToJsonElement("WRONG_THREAD")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ProjectDisposed ->
            Json.encodeToJsonElement("PROJECT_DISPOSED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ProjectNotOpen ->
            Json.encodeToJsonElement("PROJECT_NOT_OPEN")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ProjectNotInitialized ->
            Json.encodeToJsonElement("PROJECT_NOT_INITIALIZED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ProjectRootUnavailable ->
            Json.encodeToJsonElement("PROJECT_ROOT_UNAVAILABLE")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ProjectRootMalformed ->
            Json.encodeToJsonElement("PROJECT_ROOT_MALFORMED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.DumbMode ->
            Json.encodeToJsonElement("DUMB_MODE")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.GradleModelUnavailable ->
            Json.encodeToJsonElement("GRADLE_MODEL_UNAVAILABLE")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.GradleModelIncomplete ->
            Json.encodeToJsonElement("GRADLE_MODEL_INCOMPLETE")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.GradleModelAmbiguous ->
            Json.encodeToJsonElement("GRADLE_MODEL_AMBIGUOUS")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.GradleRootUnavailable ->
            Json.encodeToJsonElement("GRADLE_ROOT_UNAVAILABLE")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.GradleRootMalformed ->
            Json.encodeToJsonElement("GRADLE_ROOT_MALFORMED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ImportTimestampsIncoherent ->
            Json.encodeToJsonElement("IMPORT_TIMESTAMPS_INCOHERENT")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.VfsBatchLimitExceeded ->
            Json.encodeToJsonElement("VFS_BATCH_LIMIT_EXCEEDED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.VfsPathMalformed ->
            Json.encodeToJsonElement("VFS_PATH_MALFORMED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.SignalExhausted ->
            Json.encodeToJsonElement("SIGNAL_EXHAUSTED")
        io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ReadPreempted ->
            Json.encodeToJsonElement("READ_PREEMPTED")
        is io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure.ObservationFailed ->
            Json.encodeToJsonElement(ObservationDetail("OBSERVATION_FAILED", stage.name))
    }

private fun io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure.wireCause(): JsonElement =
    when (this) {
        io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure.ProjectDisposed ->
            Json.encodeToJsonElement("PROJECT_DISPOSED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure.DumbMode ->
            Json.encodeToJsonElement("DUMB_MODE")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure.Moved ->
            Json.encodeToJsonElement("MOVED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure.Incomparable ->
            Json.encodeToJsonElement("INCOMPARABLE")
        is io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure.Unavailable -> cause.wireCause()
    }

private fun io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.wireCause(): JsonElement =
    when (this) {
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.WrongThread ->
            Json.encodeToJsonElement("WRONG_THREAD")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ProjectNotOpen ->
            Json.encodeToJsonElement("PROJECT_NOT_OPEN")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ProjectNotInitialized ->
            Json.encodeToJsonElement("PROJECT_NOT_INITIALIZED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ProjectRootUnavailable ->
            Json.encodeToJsonElement("PROJECT_ROOT_UNAVAILABLE")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ProjectRootMalformed ->
            Json.encodeToJsonElement("PROJECT_ROOT_MALFORMED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.GradleModelUnavailable ->
            Json.encodeToJsonElement("GRADLE_MODEL_UNAVAILABLE")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.GradleModelIncomplete ->
            Json.encodeToJsonElement("GRADLE_MODEL_INCOMPLETE")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.GradleModelAmbiguous ->
            Json.encodeToJsonElement("GRADLE_MODEL_AMBIGUOUS")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.GradleRootUnavailable ->
            Json.encodeToJsonElement("GRADLE_ROOT_UNAVAILABLE")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.GradleRootMalformed ->
            Json.encodeToJsonElement("GRADLE_ROOT_MALFORMED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ImportTimestampsIncoherent ->
            Json.encodeToJsonElement("IMPORT_TIMESTAMPS_INCOHERENT")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.VfsBatchLimitExceeded ->
            Json.encodeToJsonElement("VFS_BATCH_LIMIT_EXCEEDED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.VfsPathMalformed ->
            Json.encodeToJsonElement("VFS_PATH_MALFORMED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.SignalExhausted ->
            Json.encodeToJsonElement("SIGNAL_EXHAUSTED")
        io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ReadPreempted ->
            Json.encodeToJsonElement("READ_PREEMPTED")
        is io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause.ObservationFailed ->
            Json.encodeToJsonElement(ObservationDetail("OBSERVATION_FAILED", stage.name))
    }
