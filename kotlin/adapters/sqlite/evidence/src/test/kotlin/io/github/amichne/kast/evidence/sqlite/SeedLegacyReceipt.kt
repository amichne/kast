package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.verify.HistoricalLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.LiveAddDeclarationReceiptCodec
import io.github.amichne.kast.change.verify.LiveReceiptEncoding
import io.github.amichne.kast.change.verify.ReceiptCodec
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.DriverManager
import java.util.HexFormat
import org.junit.jupiter.api.Assertions.assertEquals

/** A pre-existing database row. Production issuance cannot be driven by a decoded document. */
@OptIn(ReceiptCodec::class)
internal fun seedLegacyReceipt(database: Path, receipt: HistoricalLiveAddDeclarationReceipt) {
    val document = LiveAddDeclarationReceiptCodec.encode(receipt)
    val checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(document.toByteArray()))
    DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
        connection
            .prepareStatement(
                """INSERT INTO live_change_receipt(
            plan_identity, receipt_identity, codec_version, document, document_sha256
            ) VALUES (?, ?, ?, ?, ?)"""
            )
            .use { row ->
                row.setString(1, "plan:${receipt.plan.planId.value}")
                row.setString(2, LiveReceiptEncoding.identity(receipt))
                row.setInt(3, LiveAddDeclarationReceiptCodec.version(receipt))
                row.setString(4, document)
                row.setString(5, checksum)
                assertEquals(1, row.executeUpdate())
            }
    }
}
