package io.github.amichne.kast.cli

import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CliBoundaryDocumentsTest {
    @Test
    fun `a boundary rejection names its boundary and failure`() {
        assertEquals(
            "{\"status\":\"REJECTED\",\"boundary\":\"PROTOCOL\"," + "\"failure\":\"RESPONSE_DECODING_REJECTED\"}",
            CliBoundaryDocuments.boundaryRejected(
                    CliBoundaryExitStatus.PROTOCOL,
                    "response-decoding-rejected",
                )
                .value,
        )
    }

    @Test
    fun `text admission rejects blank process output as finite data`() {
        assertEquals(
            CliTextDocumentAdmission.Rejected(CliTextDocumentFailure.BLANK),
            CliTextDocument.admit("  "),
        )
    }
}
