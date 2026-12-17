package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PassiveRuntimeSocketTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a short installation path selects its physical socket`() {
        assertEquals(
            Refinement.Refined(temporary.resolve("state/run/c.sock")),
            privateRuntimeSocket(temporary),
        )
    }

    @Test
    fun `a long installation path uses only its admitted alias`() {
        val installation = temporary.toRealPath().resolve("long-installation-name".repeat(6))
        val directory = Files.createDirectories(installation.resolve("state/run"))
        val hash =
            MessageDigest.getInstance("SHA-256")
                .digest(directory.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(32)
        val alias = Path.of("/tmp/kast-uds-$hash")
        assertEquals(
            Refinement.Rejected(RuntimeObservationFailure.SOCKET_UNAVAILABLE),
            privateRuntimeSocket(installation),
        )
        Files.createSymbolicLink(alias, directory)
        try {
            assertEquals(Refinement.Refined(alias.resolve("c.sock")), privateRuntimeSocket(installation))
        } finally {
            Files.delete(alias)
        }
    }

    @Test
    fun `damaged or retired saved settings are named instead of hidden`() {
        assertEquals(Refinement.Refined(Unit), runtimeConfiguration(temporary))
        val configuration = Files.createDirectories(temporary.resolve("config")).resolve("environment")
        for (raw in
            listOf(
                "KAST_APP_SERVER_PUBLIC_ENDPOINT=private\n",
                "CODEX_HOME=/codex\n",
                "KAST_NOT_A_SETTING=1\n",
                "not-an-assignment\n",
            )) {
            Files.writeString(configuration, raw)
            assertEquals(
                Refinement.Rejected(RuntimeObservationFailure.CONFIGURATION_REJECTED),
                runtimeConfiguration(temporary),
                raw,
            )
        }
        Files.delete(configuration)
        Files.createSymbolicLink(configuration, temporary.resolve("missing"))
        assertEquals(
            Refinement.Rejected(RuntimeObservationFailure.CONFIGURATION_UNAVAILABLE),
            runtimeConfiguration(temporary),
        )
    }
}
