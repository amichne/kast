package io.github.amichne.kast.workspace.intellij.read.hosted

import com.google.gson.JsonParser
import io.github.amichne.kast.workspace.contract.LiveSemanticReadFailure
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HostedQueryContractTest {
    @Test
    fun `rejection wire retains the bounded failing stage and cause`() {
        val json =
            JsonParser.parseString(
                    HostedQueryWire.encode(
                        HostedQueryResult.Rejected(
                            HostedQueryFailure.LiveAuthority(LiveSemanticReadFailure.EPOCH_MOVED),
                            HostedQueryStage.MODEL_CAPTURE,
                        )
                    )
                )
                .asJsonObject
        assertEquals("rejected", json["outcome"].asString)
        assertEquals("MODEL_CAPTURE", json["stage"].asString)
        assertEquals("EPOCH_MOVED", json["detail"].asString)
        assertFalse(json.has("publication"))
    }
}
