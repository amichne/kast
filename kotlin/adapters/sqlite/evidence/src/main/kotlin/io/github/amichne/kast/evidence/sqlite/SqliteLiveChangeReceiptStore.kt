package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.verify.HistoricalLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.HistoricalLiveChangeReceipt
import io.github.amichne.kast.change.verify.HistoricalLiveReplaceBodyReceipt
import io.github.amichne.kast.change.verify.LiveAddDeclarationReceiptCodec
import io.github.amichne.kast.change.verify.LiveChangeReceiptIssuance
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.change.verify.LiveChangeReceiptStore
import io.github.amichne.kast.change.verify.LiveChangeReceiptStoreFailure
import io.github.amichne.kast.change.verify.LiveReceiptEncoding
import io.github.amichne.kast.change.verify.LiveReceiptFailure
import io.github.amichne.kast.change.verify.LiveReplaceBodyReceiptCodec
import io.github.amichne.kast.change.verify.ReceiptCodec
import io.github.amichne.kast.change.verify.VerifiedLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.VerifiedLiveReplaceBodyReceipt
import io.github.amichne.kast.evidence.contract.MutationDatabaseLocation
import io.github.amichne.kast.kernel.Refinement
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Connection
import java.sql.SQLException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal sealed interface SqliteLiveChangeReceiptStoreOpenResult {
    data class Opened(val store: SqliteLiveChangeReceiptStore) : SqliteLiveChangeReceiptStoreOpenResult

    data class Rejected(val failure: LiveChangeReceiptStoreFailure) : SqliteLiveChangeReceiptStoreOpenResult
}

/** Immutable receipts coexist with live plans and all legacy/recovery rows in the installed mutation database. */
internal const val LIVE_CHANGE_RECEIPT_SCHEMA =
    """CREATE TABLE IF NOT EXISTS live_change_receipt (
                            plan_identity TEXT PRIMARY KEY NOT NULL CHECK(length(plan_identity) = 69 AND plan_identity GLOB 'plan:[0-9a-f]*'),
                            receipt_identity TEXT UNIQUE NOT NULL CHECK(length(receipt_identity) = 72 AND receipt_identity GLOB 'receipt:[0-9a-f]*'),
                            codec_version INTEGER NOT NULL CHECK(codec_version > 0),
                            document TEXT NOT NULL,
                            document_sha256 TEXT NOT NULL CHECK(length(document_sha256) = 64)
                        ) WITHOUT ROWID"""

internal class SqliteLiveChangeReceiptStore
private constructor(private val connections: InitializedSqliteMutationRecoveryConnections) : LiveChangeReceiptStore {
    override fun issueReceipt(receipt: VerifiedLiveAddDeclarationReceipt): LiveChangeReceiptIssuance =
        persistHistorical(receipt.historical)

    override fun issueReceipt(receipt: VerifiedLiveReplaceBodyReceipt): LiveChangeReceiptIssuance =
        persistHistorical(receipt.historical)

    /**
     * Adapter-local persistence of an already admitted historical projection; public issuance requires complete proof.
     */
    @OptIn(ReceiptCodec::class)
    private fun persistHistorical(receipt: HistoricalLiveChangeReceipt): LiveChangeReceiptIssuance {
        val planIdentity = planIdentity(receipt)
        val document =
            when (receipt) {
                is HistoricalLiveAddDeclarationReceipt -> LiveAddDeclarationReceiptCodec.encode(receipt)
                is HistoricalLiveReplaceBodyReceipt -> LiveReplaceBodyReceiptCodec.encode(receipt)
            }
        val version =
            when (receipt) {
                is HistoricalLiveAddDeclarationReceipt -> LiveAddDeclarationReceiptCodec.version(receipt)
                is HistoricalLiveReplaceBodyReceipt -> LiveReplaceBodyReceiptCodec.version(receipt)
            }
        val digest = digest(document)
        val identity = LiveReceiptEncoding.identity(receipt)
        return storage({ LiveChangeReceiptIssuance.Rejected(it) }) {
            connections.use { connection ->
                if (connection.hasWithheld(planIdentity))
                    return@use LiveChangeReceiptIssuance.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION)
                connection
                    .prepareStatement(
                        """INSERT OR IGNORE INTO live_change_receipt(
                    plan_identity, receipt_identity, codec_version, document, document_sha256
                ) VALUES (?, ?, ?, ?, ?)"""
                    )
                    .use { statement ->
                        statement.setString(1, planIdentity.value)
                        statement.setString(2, identity)
                        statement.setInt(RECEIPT_VERSION_PARAMETER, version)
                        statement.setString(RECEIPT_DOCUMENT_PARAMETER, document)
                        statement.setString(RECEIPT_DIGEST_PARAMETER, digest)
                        statement.executeUpdate()
                    }
                val expected =
                    LiveReceiptRow(
                        receiptIdentity = identity,
                        version = StoredInteger.Exact(version.toLong()),
                        document = document,
                        digest = digest,
                    )
                connection.confirmReceipt(planIdentity, expected)
            }
        }
    }

    private fun Connection.confirmReceipt(
        identity: ChangePlanIdentity,
        expected: LiveReceiptRow,
    ): LiveChangeReceiptIssuance {
        val row =
            when (val observed = receiptRow(identity)) {
                LiveReceiptRowObservation.Missing ->
                    return LiveChangeReceiptIssuance.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION)
                is LiveReceiptRowObservation.Found -> observed.row
            }
        if (row != expected) return LiveChangeReceiptIssuance.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION)
        return when (val loaded = decode(connections.paths, identity, row)) {
            is LiveChangeReceiptLookup.Found -> LiveChangeReceiptIssuance.Issued(loaded.receipt)
            LiveChangeReceiptLookup.Missing ->
                LiveChangeReceiptIssuance.Rejected(LiveChangeReceiptStoreFailure.STORAGE_UNAVAILABLE)
            is LiveChangeReceiptLookup.Rejected -> LiveChangeReceiptIssuance.Rejected(loaded.failure)
        }
    }

    override fun loadReceipt(planIdentity: ChangePlanIdentity): LiveChangeReceiptLookup =
        storage({ LiveChangeReceiptLookup.Rejected(it) }) {
            connections.use { connection ->
                when (val observed = connection.receiptRow(planIdentity)) {
                    LiveReceiptRowObservation.Missing -> LiveChangeReceiptLookup.Missing
                    is LiveReceiptRowObservation.Found ->
                        if (connection.hasWithheld(planIdentity))
                            LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD)
                        else decode(connections.paths, planIdentity, observed.row)
                }
            }
        }

    companion object {
        internal fun retain(
            connections: InitializedSqliteMutationRecoveryConnections
        ): SqliteLiveChangeReceiptStoreOpenResult =
            try {
                connections.use { connection ->
                    connection.createStatement().use { statement ->
                        statement.execute(LIVE_CHANGE_RECEIPT_SCHEMA)
                    }
                }

                SqliteLiveChangeReceiptStoreOpenResult.Opened(SqliteLiveChangeReceiptStore(connections))
            } catch (_: java.sql.SQLException) {
                SqliteLiveChangeReceiptStoreOpenResult.Rejected(LiveChangeReceiptStoreFailure.STORAGE_UNAVAILABLE)
            }

        fun open(location: MutationDatabaseLocation): SqliteLiveChangeReceiptStoreOpenResult {
            val path =
                when (val result = admitHostedDatabasePath(location.valueAtSqliteBoundary())) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected ->
                        return SqliteLiveChangeReceiptStoreOpenResult.Rejected(
                            LiveChangeReceiptStoreFailure.STORAGE_UNAVAILABLE
                        )
                }
            val database =
                when (val admitted = SqliteMutationRecoveryDatabase.admit(path)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected ->
                        return SqliteLiveChangeReceiptStoreOpenResult.Rejected(
                            LiveChangeReceiptStoreFailure.STORAGE_UNAVAILABLE
                        )
                }
            return try {
                val connections = SqliteMutationRecoveryConnections(database).initialize()
                retain(connections)
            } catch (_: Exception) {
                SqliteLiveChangeReceiptStoreOpenResult.Rejected(LiveChangeReceiptStoreFailure.STORAGE_UNAVAILABLE)
            }
        }
    }
}

private data class LiveReceiptRow(
    val receiptIdentity: String,
    val version: StoredInteger,
    val document: String,
    val digest: String,
)

private sealed interface LiveReceiptRowObservation {
    data object Missing : LiveReceiptRowObservation

    data class Found(val row: LiveReceiptRow) : LiveReceiptRowObservation
}

private fun Connection.receiptRow(identity: ChangePlanIdentity): LiveReceiptRowObservation =
    prepareStatement(
            "SELECT receipt_identity, codec_version, document, document_sha256 " +
                "FROM live_change_receipt WHERE plan_identity = ?"
        )
        .use { statement ->
            statement.setString(1, identity.value)
            statement.executeQuery().use { rows ->
                if (!rows.next()) LiveReceiptRowObservation.Missing
                else
                    LiveReceiptRowObservation.Found(
                        LiveReceiptRow(
                            receiptIdentity = rows.getString("receipt_identity"),
                            version = rows.storedInteger("codec_version"),
                            document = rows.getString("document"),
                            digest = rows.getString("document_sha256"),
                        )
                    )
            }
        }

private fun planIdentity(receipt: HistoricalLiveChangeReceipt): ChangePlanIdentity =
    checkNotNull(ChangePlanIdentity.parse("plan:${receipt.plan.planId.value}"))

@Serializable private data class StoredReceiptKind(val content: StoredReceiptContentKind)

@Serializable private data class StoredReceiptContentKind(val kind: String, val version: Int)

private val receiptHeader = Json { ignoreUnknownKeys = true }

private fun digest(value: String): String =
    java.util.HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)))

private inline fun <T> storage(rejected: (LiveChangeReceiptStoreFailure) -> T, action: () -> T): T =
    try {
        action()
    } catch (_: SQLException) {
        rejected(LiveChangeReceiptStoreFailure.STORAGE_UNAVAILABLE)
    }

private const val RECEIPT_VERSION_PARAMETER = 3
private const val RECEIPT_DOCUMENT_PARAMETER = 4
private const val RECEIPT_DIGEST_PARAMETER = 5

@OptIn(ReceiptCodec::class)
private fun decode(
    paths: MutationPathSyntax,
    planIdentity: ChangePlanIdentity,
    row: LiveReceiptRow,
): LiveChangeReceiptLookup {
    if (row.version !is StoredInteger.Exact)
        return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD)
    if (row.version.value !in 1L..LiveAddDeclarationReceiptCodec.VERSION.toLong())
        return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.VERSION_UNSUPPORTED)
    if (digest(row.document) != row.digest)
        return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD)
    val content =
        try {
            receiptHeader.decodeFromString<StoredReceiptKind>(row.document).content
        } catch (_: SerializationException) {
            return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD)
        }
    if (content.version.toLong() != row.version.value)
        return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD)
    val decoded =
        when (content.kind) {
            "LIVE_ADD_DECLARATION_RECEIPT" -> LiveAddDeclarationReceiptCodec.decode(paths, row.document)
            "LIVE_REPLACE_BODY_RECEIPT" -> LiveReplaceBodyReceiptCodec.decode(paths, row.document)
            else -> return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.VERSION_UNSUPPORTED)
        }
    val receipt: HistoricalLiveChangeReceipt =
        when (decoded) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected ->
                return LiveChangeReceiptLookup.Rejected(
                    when (decoded.failure) {
                        LiveReceiptFailure.VERSION_UNSUPPORTED -> LiveChangeReceiptStoreFailure.VERSION_UNSUPPORTED
                        else -> LiveChangeReceiptStoreFailure.CORRUPT_RECORD
                    }
                )
        }
    if (LiveReceiptEncoding.identity(receipt) != row.receiptIdentity || planIdentity(receipt) != planIdentity) {
        return LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD)
    }
    return LiveChangeReceiptLookup.Found(receipt)
}

internal fun Connection.loadLiveChangeReceipt(
    paths: MutationPathSyntax,
    planIdentity: ChangePlanIdentity,
): LiveChangeReceiptLookup =
    when (val observed = receiptRow(planIdentity)) {
        LiveReceiptRowObservation.Missing -> LiveChangeReceiptLookup.Missing
        is LiveReceiptRowObservation.Found -> decode(paths, planIdentity, observed.row)
    }
