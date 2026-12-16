package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicAffectedDiagnosticsTest {
    private fun document(name: String) =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/affected/$name")).readText()).jsonObject

    @Test
    fun `a complete document with exhaustive coverage gives the range of each error and of no warning`() {
        assertEquals(
            AffectedDiagnosticRead.Checked(listOf(AffectedError(0, 3))),
            affectedDiagnosticRead(ToolRpcReply.Complete(document("diagnostics-complete.json"))),
        )
    }

    @Test
    fun `a document that proves less than every diagnostic of its file is no check`() {
        val complete = document("diagnostics-complete.json")

        assertEquals(
            AffectedDiagnosticRead.Qualified,
            affectedDiagnosticRead(ToolRpcReply.Complete(document("diagnostics-unanalyzed.json"))),
        )
        assertEquals(AffectedDiagnosticRead.Qualified, affectedDiagnosticRead(ToolRpcReply.Qualified(complete)))
        assertEquals(
            AffectedDiagnosticRead.Rejected,
            affectedDiagnosticRead(ToolRpcReply.Complete(document("diagnostics-unknown-severity.json"))),
        )
        assertEquals(AffectedDiagnosticRead.Rejected, affectedDiagnosticRead(ToolRpcReply.RejectedDocument(complete)))
        assertEquals(
            AffectedDiagnosticRead.Rejected,
            affectedDiagnosticRead(ToolRpcReply.Rejected(ToolRpcFailure.INVALID_ARGUMENTS)),
        )
    }

    @Test
    fun `the public contract admits the diagnostics check and the name search of a removal`() {
        val check = CliDiagnosticInput("src/main/Use.kt", AFFECTED_DIAGNOSTICS.toLong(), null, null, false)
        val search = CliEnvelope(searchAction("old"))

        val checked =
            PublicToolContract.admit(
                PublicToolIdentity.CHECK_DIAGNOSTICS,
                flagJson.encodeToJsonElement(CliDiagnosticInput.serializer(), check).jsonObject,
                PublicToolCatalog.COMMON,
            )
        val searched =
            PublicToolContract.admit(
                PublicToolIdentity.QUERY_SYMBOLS,
                flagJson.encodeToJsonElement(CliEnvelope.serializer(), search).jsonObject,
                PublicToolCatalog.COMMON,
            )

        assertTrue(checked is Refinement.Refined, "$checked")
        assertTrue(searched is Refinement.Refined, "$searched")
    }
}
