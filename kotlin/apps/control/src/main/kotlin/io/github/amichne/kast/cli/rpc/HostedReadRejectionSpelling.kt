@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.rpc

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The Host's read rejection, as hosted runtime v3 writes it, reaches public stdout in the public spelling of
 * contract 24. The Host wire is unchanged; Control reads the Host spelling here and nowhere else on the way to stdout.
 * Every other document passes through unchanged.
 */
internal fun publicHostedReadSpelling(document: JsonObject): JsonObject =
    when (val read = hostedReadRejection(document)) {
        is HostedReadDocument.Rejection ->
            hostedSpellingJson.encodeToJsonElement(PublicReadRejection.serializer(), read.rejection.public()).jsonObject
        HostedReadDocument.Other -> document
    }

/** Which packaged Host schema a public schema spelling describes. */
internal enum class HostedSchemaDocument {
    /** `hosted-query.schema.json`: its read rejection reaches stdout whole. */
    READ,

    /**
     * `hosted-endpoint.schema.json`: it shares the recovery and detail definitions; its descriptor never reaches
     * stdout.
     */
    ENDPOINT,
}

/** The Host's camelCase fields of the read rejection and their public spelling. */
private enum class HostReadField(val host: String, val public: String) {
    SCHEMA_VERSION("schemaVersion", "schema_version"),
    UNTRACED_HOLDERS("untracedHolders", "untraced_holders"),
}

/**
 * A packaged Host schema's text, with the same public spellings that [publicHostedReadSpelling] writes, so the
 * published output schema describes what stdout carries. The recovery kinds come from [HostReadRecoveryKind] itself.
 */
internal fun publicHostedSchemaSpelling(text: String, document: HostedSchemaDocument): String {
    val descriptor = HostReadRecoveryKind.serializer().descriptor
    val kinds = HostReadRecoveryKind.entries.map { "\"${descriptor.getElementName(it.ordinal)}\"" to "\"${it.name}\"" }
    val fields =
        when (document) {
            HostedSchemaDocument.READ -> HostReadField.entries
            HostedSchemaDocument.ENDPOINT -> listOf(HostReadField.UNTRACED_HOLDERS)
        }.map { "\"${it.host}\"" to "\"${it.public}\"" }
    val outcome =
        when (document) {
            HostedSchemaDocument.READ -> listOf("\"rejected\"" to "\"${PublicReadOutcome.REJECTED.name}\"")
            HostedSchemaDocument.ENDPOINT -> emptyList()
        }
    return (kinds + fields + outcome).fold(text) { spelled, (host, public) -> spelled.replace(host, public) }
}

/** Whether a public document is the Host's rejection of a read whose model or source moved, so it can restart. */
internal fun isMovedPublicRead(document: JsonObject): Boolean =
    try {
        lenientJson.decodeFromJsonElement(PublicMovedRead.serializer(), document).schemaVersion == 1
    } catch (_: SerializationException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

private sealed interface HostedReadDocument {
    data class Rejection(val rejection: HostReadRejection) : HostedReadDocument

    data object Other : HostedReadDocument
}

/**
 * Only a document that the Host DTO reproduces exactly is a Host read rejection. Anything else, such as an explicit
 * null budget, stays as it is and meets the public schema unchanged, so the projection never hides a contradiction.
 */
private fun hostedReadRejection(document: JsonObject): HostedReadDocument =
    try {
        val rejection = hostedSpellingJson.decodeFromJsonElement(HostReadRejection.serializer(), document)
        if (hostedSpellingJson.encodeToJsonElement(HostReadRejection.serializer(), rejection) == document)
            HostedReadDocument.Rejection(rejection)
        else HostedReadDocument.Other
    } catch (_: SerializationException) {
        HostedReadDocument.Other
    } catch (_: IllegalArgumentException) {
        HostedReadDocument.Other
    }

/** The Host's closed read rejection: `hosted-query.schema.json`, the variant whose outcome is `rejected`. */
@Serializable
private data class HostReadRejection(
    val failure: JsonElement,
    val detail: JsonElement,
    val stage: JsonElement,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val recovery: HostReadRecovery? = null,
    val schemaVersion: Int,
    val outcome: HostReadOutcome,
    @SerialName("execution_budget") @EncodeDefault(EncodeDefault.Mode.NEVER) val executionBudget: JsonElement? = null,
)

@Serializable
private enum class HostReadOutcome {
    @SerialName("rejected") REJECTED
}

@Serializable
private data class HostReadRecovery(
    val kind: HostReadRecoveryKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val instruction: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val check: JsonElement? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val required: JsonElement? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val remediation: JsonElement? = null,
)

/** Every recovery kind of the Host's `readRecovery` definition, in its Host spelling. */
@Serializable
internal enum class HostReadRecoveryKind {
    @SerialName("increase_host_deadline") INCREASE_HOST_DEADLINE,
    @SerialName("increase_caller_timeout") INCREASE_CALLER_TIMEOUT,
    @SerialName("after_state_change") AFTER_STATE_CHANGE,
    @SerialName("after_indexing") AFTER_INDEXING,
    @SerialName("reduce_read_work") REDUCE_READ_WORK,
    @SerialName("cancelled") CANCELLED,
    @SerialName("save_source") SAVE_SOURCE,
    @SerialName("wait_for_capacity") WAIT_FOR_CAPACITY,
    @SerialName("restart_read") RESTART_READ,
    @SerialName("review_failure") REVIEW_FAILURE,
    @SerialName("retained_state_unavailable") RETAINED_STATE_UNAVAILABLE,
    @SerialName("reduce_retained_work") REDUCE_RETAINED_WORK,
}

/** The reader-wait detail of `READER_WAIT_EXPIRED`, the one detail whose field the Host spells in camelCase. */
@Serializable private data class HostReaderWaitDetail(val holders: List<String>, val untracedHolders: Long)

@Serializable
private data class PublicReadRejection(
    val failure: JsonElement,
    val detail: JsonElement,
    val stage: JsonElement,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val recovery: PublicReadRecovery? = null,
    @SerialName("schema_version") val schemaVersion: Int,
    val outcome: PublicReadOutcome,
    @SerialName("execution_budget") @EncodeDefault(EncodeDefault.Mode.NEVER) val executionBudget: JsonElement? = null,
)

@Serializable
private enum class PublicReadOutcome {
    REJECTED
}

@Serializable
private data class PublicReadRecovery(
    val kind: PublicReadRecoveryKind,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val instruction: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val check: JsonElement? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val required: JsonElement? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val remediation: JsonElement? = null,
)

@Serializable
private enum class PublicReadRecoveryKind {
    INCREASE_HOST_DEADLINE,
    INCREASE_CALLER_TIMEOUT,
    AFTER_STATE_CHANGE,
    AFTER_INDEXING,
    REDUCE_READ_WORK,
    CANCELLED,
    SAVE_SOURCE,
    WAIT_FOR_CAPACITY,
    RESTART_READ,
    REVIEW_FAILURE,
    RETAINED_STATE_UNAVAILABLE,
    REDUCE_RETAINED_WORK,
}

@Serializable
private data class PublicReaderWaitDetail(
    val holders: List<String>,
    @SerialName("untraced_holders") val untracedHolders: Long,
)

private fun HostReadRejection.public(): PublicReadRejection =
    PublicReadRejection(
        failure = failure,
        detail = publicDetail(detail),
        stage = stage,
        recovery = recovery?.public(),
        schemaVersion = schemaVersion,
        outcome =
            when (outcome) {
                HostReadOutcome.REJECTED -> PublicReadOutcome.REJECTED
            },
        executionBudget = executionBudget,
    )

private fun HostReadRecovery.public(): PublicReadRecovery =
    PublicReadRecovery(kind.public(), instruction, check, required, remediation)

private fun HostReadRecoveryKind.public(): PublicReadRecoveryKind =
    when (this) {
        HostReadRecoveryKind.INCREASE_HOST_DEADLINE -> PublicReadRecoveryKind.INCREASE_HOST_DEADLINE
        HostReadRecoveryKind.INCREASE_CALLER_TIMEOUT -> PublicReadRecoveryKind.INCREASE_CALLER_TIMEOUT
        HostReadRecoveryKind.AFTER_STATE_CHANGE -> PublicReadRecoveryKind.AFTER_STATE_CHANGE
        HostReadRecoveryKind.AFTER_INDEXING -> PublicReadRecoveryKind.AFTER_INDEXING
        HostReadRecoveryKind.REDUCE_READ_WORK -> PublicReadRecoveryKind.REDUCE_READ_WORK
        HostReadRecoveryKind.CANCELLED -> PublicReadRecoveryKind.CANCELLED
        HostReadRecoveryKind.SAVE_SOURCE -> PublicReadRecoveryKind.SAVE_SOURCE
        HostReadRecoveryKind.WAIT_FOR_CAPACITY -> PublicReadRecoveryKind.WAIT_FOR_CAPACITY
        HostReadRecoveryKind.RESTART_READ -> PublicReadRecoveryKind.RESTART_READ
        HostReadRecoveryKind.REVIEW_FAILURE -> PublicReadRecoveryKind.REVIEW_FAILURE
        HostReadRecoveryKind.RETAINED_STATE_UNAVAILABLE -> PublicReadRecoveryKind.RETAINED_STATE_UNAVAILABLE
        HostReadRecoveryKind.REDUCE_RETAINED_WORK -> PublicReadRecoveryKind.REDUCE_RETAINED_WORK
    }

/** The detail union keeps its public spelling except the reader-wait detail, which this renames field by field. */
private fun publicDetail(detail: JsonElement): JsonElement =
    try {
        val wait = hostedSpellingJson.decodeFromJsonElement(HostReaderWaitDetail.serializer(), detail)
        hostedSpellingJson.encodeToJsonElement(
            PublicReaderWaitDetail.serializer(),
            PublicReaderWaitDetail(wait.holders, wait.untracedHolders),
        )
    } catch (_: SerializationException) {
        detail
    } catch (_: IllegalArgumentException) {
        detail
    }

/** The public moved read: the Host's `FRESHNESS_REJECTED`/`MOVED` rejection from a stage that restarts the read. */
@Serializable
private data class PublicMovedRead(
    @SerialName("schema_version") val schemaVersion: Int,
    val outcome: PublicReadOutcome,
    val failure: PublicMovedReadFailure,
    val detail: PublicMovedReadDetail,
    val stage: PublicMovedReadStage,
)

@Serializable
private enum class PublicMovedReadFailure {
    FRESHNESS_REJECTED
}

@Serializable
private enum class PublicMovedReadDetail {
    MOVED
}

@Serializable
private enum class PublicMovedReadStage {
    EPOCH_OBSERVATION,
    MODEL_CAPTURE,
    CONTENT_REVALIDATION,
}

private val hostedSpellingJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

private val lenientJson = Json { ignoreUnknownKeys = true }
