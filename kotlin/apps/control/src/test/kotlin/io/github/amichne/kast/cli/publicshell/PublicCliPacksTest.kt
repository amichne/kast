package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolCanonical
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackSelection
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicCliPacksTest {
    @Test
    fun `without --packs a run applies no pack`() {
        assertNull(run("query", "--name", "Steps").packs)
    }

    @Test
    fun `a bare --packs applies every declared pack and never consumes the next word`() {
        assertEquals(QueryCallbackEffectPacksDocument.All, run("query", "--packs", "--name", "Steps").packs)
    }

    @Test
    fun `--packs with ids applies only those, sorted`() {
        val packs = run("query", "--name", "Steps", "--packs=acme-steps,acme-mocking").packs
        assertEquals(
            listOf("acme-mocking", "acme-steps"),
            ((packs as QueryCallbackEffectPacksDocument.Named).selection() as CallbackEffectPackSelection.Named)
                .ids
                .map {
                    it.value
                },
        )
    }

    @Test
    fun `an empty, repeated, or malformed pack id list rejects before admission`() {
        listOf(
                listOf("query", "--name", "Steps", "--packs="),
                listOf("query", "--name", "Steps", "--packs=a,a"),
                listOf("query", "--name", "Steps", "--packs=a,,b"),
                listOf("query", "--name", "Steps", "--packs=-a"),
                listOf("query", "--name", "Steps", "--packs", "--packs"),
                listOf("query", "--name", "Steps", "--retain=x"),
            )
            .forEach { assertTrue(parsePublicCliArguments(it) is Refinement.Rejected, it.toString()) }
    }

    private fun run(vararg argv: String): QueryRunRequest.Run {
        val canonical = (admission(arguments(query(*argv))) as Refinement.Refined).value.canonical
        return (canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
    }
}
