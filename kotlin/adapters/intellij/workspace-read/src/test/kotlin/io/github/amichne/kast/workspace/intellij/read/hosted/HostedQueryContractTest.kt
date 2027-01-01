package io.github.amichne.kast.workspace.intellij.read.hosted

import com.google.gson.JsonParser
import io.github.amichne.kast.workspace.intellij.read.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HostedQueryContractTest {
    @Test
    fun `rejection wire retains the bounded failing stage and model causes`() {
        val json =
            JsonParser.parseString(
                    HostedQueryWire.encode(
                        HostedQueryResult.Rejected(
                            HostedQueryFailure.ModelCapture(
                                DetachedModelCapture.Rejected(DetachedModelCaptureFailure.SDK_UNAVAILABLE)
                            ),
                            HostedQueryStage.MODEL_CAPTURE,
                        )
                    )
                )
                .asJsonObject
        assertEquals("rejected", json["outcome"].asString)
        assertEquals("MODEL_CAPTURE", json["stage"].asString)
        assertEquals("SDK_UNAVAILABLE", json["detail"].asJsonArray.single().asString)
        assertFalse(json.has("publication"))
    }
}
