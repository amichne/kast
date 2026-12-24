package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.verify.BindingComparisonScope
import io.github.amichne.kast.change.verify.HistoricalBindingComparison
import io.github.amichne.kast.change.verify.HistoricalLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.LiveAddDeclarationReceiptCodec
import io.github.amichne.kast.change.verify.LiveChangeReceiptIssuance
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.change.verify.LiveChangeReceiptStoreFailure
import io.github.amichne.kast.change.verify.LiveReceiptFailure
import io.github.amichne.kast.change.verify.ReceiptCodec
import io.github.amichne.kast.evidence.contract.HostedWorkspaceStateLocation
import io.github.amichne.kast.evidence.contract.KastUserStateRoot
import io.github.amichne.kast.evidence.contract.MutationDatabaseLocation
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

@OptIn(ReceiptCodec::class)
class SqliteLiveChangeReceiptStoreTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `historical receipt with unsupported embedded plan stays rejected`() {
        val historical = checkNotNull(javaClass.getResource("/live-add-declaration-receipt-v1.json")).readText()
        assertEquals(
            LiveReceiptFailure.PLAN_MISMATCH,
            assertInstanceOf<Refinement.Rejected<LiveReceiptFailure>>(
                    LiveAddDeclarationReceiptCodec.decode(MutationPathSyntax(temporary.fileSystem), historical)
                )
                .failure,
        )
    }

    @Test
    fun `historical receipt survives replacement and returns its original before after approval and scope`() {
        val location = location()
        val receipt = fixture()
        seed(location, receipt)
        val replacement = open(location)
        val restored = assertInstanceOf<LiveChangeReceiptLookup.Found>(replacement.loadReceipt(planIdentity(receipt)))
        val restoredAddition = assertInstanceOf<HistoricalLiveAddDeclarationReceipt>(restored.receipt)
        assertEquals(receipt.identity, restored.identity)
        assertEquals(
            LiveAddDeclarationReceiptCodec.encode(receipt),
            LiveAddDeclarationReceiptCodec.encode(restoredAddition),
        )
        assertEquals(receipt.before.reference, restoredAddition.before.reference)
        assertEquals(receipt.after.reference, restoredAddition.after.reference)
        assertEquals(
            (receipt.execution as io.github.amichne.kast.change.verify.HistoricalLiveApproval).call,
            (restoredAddition.execution as io.github.amichne.kast.change.verify.HistoricalLiveApproval).call,
        )
        assertEquals(receipt.recovery, restoredAddition.recovery)
        assertEquals(
            1,
            database(location) { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT count(*) FROM live_change_receipt").use { rows ->
                        rows.next()
                        rows.getInt(1)
                    }
                }
            },
        )
    }

    @Test
    fun `concurrent persistence creates one immutable receipt`() {
        val location = location()
        val receipt = verified(location)
        val store = open(location)
        val executor = Executors.newFixedThreadPool(4)
        val results =
            try {
                executor.invokeAll(List(8) { Callable { store.issueReceipt(receipt) } }).map { it.get() }
            } finally {
                executor.shutdownNow()
            }
        assertEquals(
            listOf(receipt.identity),
            results.map { assertInstanceOf<LiveChangeReceiptIssuance.Issued>(it).identity }.distinct(),
        )
        val replacement = open(location)
        assertEquals(
            receipt.identity,
            assertInstanceOf<LiveChangeReceiptIssuance.Issued>(replacement.issueReceipt(receipt)).identity,
        )
        assertEquals(
            receipt.identity,
            assertInstanceOf<LiveChangeReceiptLookup.Found>(
                    replacement.loadReceipt(
                        checkNotNull(ChangePlanIdentity.parse("plan:${receipt.historical.plan.planId.value}"))
                    )
                )
                .identity,
        )
        assertEquals(
            1,
            database(location) { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT count(*) FROM live_change_receipt").use { rows ->
                        rows.next()
                        rows.getInt(1)
                    }
                }
            },
        )
    }

    @Test
    fun `missing corrupt and colliding records remain distinct and immutable`() {
        val location = location()
        val store = open(location)
        val receipt = verified(location)
        val plan = checkNotNull(ChangePlanIdentity.parse("plan:${receipt.historical.plan.planId.value}"))
        assertEquals(LiveChangeReceiptLookup.Missing, store.loadReceipt(plan))
        assertInstanceOf<LiveChangeReceiptIssuance.Issued>(store.issueReceipt(receipt))
        database(location) { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("UPDATE live_change_receipt SET document_sha256 = '${"0".repeat(64)}'")
            }
        }
        assertEquals(LiveChangeReceiptStoreFailure.CORRUPT_RECORD, rejected(open(location).loadReceipt(plan)))
        assertEquals(
            LiveChangeReceiptStoreFailure.IDENTITY_COLLISION,
            assertInstanceOf<LiveChangeReceiptIssuance.Rejected>(store.issueReceipt(receipt)).failure,
        )
        assertEquals(LiveChangeReceiptStoreFailure.CORRUPT_RECORD, rejected(open(location).loadReceipt(plan)))
    }

    @Test
    fun `stored historical receipt retains codec version and rejects a different supported row version`() {
        val location = location()
        val receipt = fixture()
        seed(location, receipt)
        database(location) { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT codec_version FROM live_change_receipt").use { rows ->
                    rows.next()
                    assertEquals(1L, rows.getLong(1))
                }
                statement.executeUpdate("UPDATE live_change_receipt SET codec_version = 2")
            }
        }
        assertEquals(
            LiveChangeReceiptStoreFailure.CORRUPT_RECORD,
            rejected(open(location).loadReceipt(planIdentity(receipt))),
        )
        database(location) { connection ->
            connection.createStatement().use { it.executeUpdate("UPDATE live_change_receipt SET codec_version = 3") }
        }
        assertEquals(
            LiveChangeReceiptStoreFailure.CORRUPT_RECORD,
            rejected(open(location).loadReceipt(planIdentity(receipt))),
        )
    }

    @Test
    fun `a receipt with a stored binding comparison survives replacement under codec version three`() {
        val location = location()
        val receipt =
            LiveAddDeclarationReceiptCodec.decode(
                    MutationPathSyntax(temporary.fileSystem),
                    checkNotNull(javaClass.getResource("/live-add-declaration-receipt-v3.json")).readText().trim(),
                )
                .refined()
        seed(location, receipt)
        database(location) { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT codec_version FROM live_change_receipt").use { rows ->
                    rows.next()
                    assertEquals(3L, rows.getLong(1))
                }
            }
        }
        val restored =
            assertInstanceOf<LiveChangeReceiptLookup.Found>(open(location).loadReceipt(planIdentity(receipt))).receipt
                as HistoricalLiveAddDeclarationReceipt
        assertEquals(receipt.identity, restored.identity)
        val compared = assertInstanceOf<HistoricalBindingComparison.Compared>(restored.bindings)
        assertEquals(BindingComparisonScope.WORKSPACE_SOURCES, compared.scope)
    }

    @Test
    fun `unknown row versions including integers wider than Int fail closed`() {
        val location = location()
        val receipt = fixture()
        seed(location, receipt)
        for (version in listOf(4L, 4294967297L)) {
            database(location) { connection ->
                connection.prepareStatement("UPDATE live_change_receipt SET codec_version = ?").use { statement ->
                    statement.setLong(1, version)
                    statement.executeUpdate()
                }
            }
            assertEquals(
                LiveChangeReceiptStoreFailure.VERSION_UNSUPPORTED,
                rejected(open(location).loadReceipt(planIdentity(receipt))),
            )
        }
    }

    @Test
    fun `text and fractional receipt versions cannot be coerced to a supported integer`() {
        val location = location()
        val receipt = fixture()
        seed(location, receipt)
        for (version in listOf("1bad", 1.5)) {
            database(location) { connection ->
                connection.prepareStatement("UPDATE live_change_receipt SET codec_version = ?").use { statement ->
                    statement.setObject(1, version)
                    assertEquals(1, statement.executeUpdate())
                }
            }
            assertEquals(
                LiveChangeReceiptStoreFailure.CORRUPT_RECORD,
                rejected(open(location).loadReceipt(planIdentity(receipt))),
            )
        }
    }

    @Test
    fun `recomputed storage checksum cannot hide tampered original invocation or receipt identity`() {
        val location = location()
        val receipt = fixture()
        seed(location, receipt)
        val changed = LiveAddDeclarationReceiptCodec.encode(receipt).replace("fixture-call", "different-call")
        val digest =
            MessageDigest.getInstance("SHA-256").digest(changed.toByteArray()).joinToString("") { byte ->
                "%02x".format(java.util.Locale.ROOT, byte)
            }
        database(location) { connection ->
            connection.prepareStatement("UPDATE live_change_receipt SET document = ?, document_sha256 = ?").use {
                statement ->
                statement.setString(1, changed)
                statement.setString(2, digest)
                statement.executeUpdate()
            }
        }
        assertEquals(
            LiveChangeReceiptStoreFailure.CORRUPT_RECORD,
            rejected(open(location).loadReceipt(planIdentity(receipt))),
        )
    }

    @Test
    fun `receipt table initialization preserves legacy and durable recovery evidence`() {
        val location = location()
        val legacy =
            assertInstanceOf<SqliteMutationRecoveryJournalOpenResult.Opened>(
                SqliteMutationRecoveryJournal.open(location)
            )
        val recovery = MutationRecoveryEvidenceFixture()
        assertInstanceOf<MutationRecoveryPersistResult.Durable<*>>(legacy.journal.prepare(recovery.prepared))
        database(location) { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """CREATE TABLE hosted_change_plan(
                        identity TEXT PRIMARY KEY, plan_id TEXT, document TEXT, document_sha256 TEXT
                    )"""
                )
            }
            connection
                .prepareStatement(
                    "INSERT INTO hosted_change_plan(identity, plan_id, document, document_sha256) VALUES (?, ?, ?, ?)"
                )
                .use { statement ->
                    statement.setString(1, "plan:${"a".repeat(64)}")
                    statement.setString(2, "b".repeat(64))
                    statement.setString(3, "legacy-record-preserved")
                    statement.setString(4, "c".repeat(64))
                    statement.executeUpdate()
                }
        }
        val current = verified(location)
        assertInstanceOf<LiveChangeReceiptIssuance.Issued>(open(location).issueReceipt(current))
        val reopened =
            assertInstanceOf<SqliteMutationRecoveryJournalOpenResult.Opened>(
                SqliteMutationRecoveryJournal.open(location)
            )
        assertEquals(
            recovery.prepared.digest,
            assertInstanceOf<MutationRecoveryLoadResult.Found>(reopened.journal.load(recovery.binding)).record.digest,
        )
        assertEquals(
            "legacy-record-preserved",
            database(location) { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT document FROM hosted_change_plan").use { rows ->
                        rows.next()
                        rows.getString(1)
                    }
                }
            },
        )
    }

    private fun location() =
        HostedWorkspaceStateLocation.locate(
                KastUserStateRoot.parse(temporary.toRealPath().toString()).refined(),
                CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined(),
            )
            .refined()
            .mutationDatabase

    private fun verified(location: MutationDatabaseLocation) =
        ReplaceReceiptFixture(SqliteHostedChangeStores.open(location).refined()).verified()

    private fun seed(location: MutationDatabaseLocation, receipt: HistoricalLiveAddDeclarationReceipt) {
        open(location)
        seedLegacyReceipt(Path.of(location.valueAtSqliteBoundary()), receipt)
    }

    private fun open(location: MutationDatabaseLocation) =
        assertInstanceOf<SqliteLiveChangeReceiptStoreOpenResult.Opened>(SqliteLiveChangeReceiptStore.open(location))
            .store

    private fun fixture() =
        LiveAddDeclarationReceiptCodec.decode(
                MutationPathSyntax(temporary.fileSystem),
                checkNotNull(javaClass.getResource("/live-add-declaration-receipt-v1-plan-v2.json")).readText(),
            )
            .refined()

    private fun planIdentity(receipt: HistoricalLiveAddDeclarationReceipt) =
        checkNotNull(ChangePlanIdentity.parse("plan:${receipt.plan.planId.value}"))

    private fun rejected(result: LiveChangeReceiptLookup) =
        assertInstanceOf<LiveChangeReceiptLookup.Rejected>(result).failure

    private fun <T> database(location: MutationDatabaseLocation, action: (Connection) -> T): T =
        DriverManager.getConnection("jdbc:sqlite:${location.valueAtSqliteBoundary()}").use(action)

    private fun <T, F> Refinement<T, F>.refined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value
}
