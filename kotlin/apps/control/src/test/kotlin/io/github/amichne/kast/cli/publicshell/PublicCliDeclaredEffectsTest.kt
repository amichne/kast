package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolCanonical
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetSelection
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicCliDeclaredEffectsTest {
    @Test
    fun `without --declared-effects a run applies no set`() {
        assertNull(run("query", "--name", "Steps").declaredEffects)
    }

    @Test
    fun `a bare --declared-effects applies every declared set and never consumes the next word`() {
        assertEquals(
            QueryDeclaredEffectSetsDocument.All,
            run("query", "--declared-effects", "--name", "Steps").declaredEffects,
        )
    }

    @Test
    fun `--declared-effects with ids applies only those, sorted`() {
        val sets = run("query", "--name", "Steps", "--declared-effects=acme-steps,acme-mocking").declaredEffects
        assertEquals(
            listOf("acme-mocking", "acme-steps"),
            ((sets as QueryDeclaredEffectSetsDocument.Named).selection() as DeclaredEffectSetSelection.Named)
                .ids
                .map {
                    it.value
                },
        )
    }

    @Test
    fun `an empty, repeated, or malformed set id list rejects before admission`() {
        listOf(
                listOf("query", "--name", "Steps", "--declared-effects="),
                listOf("query", "--name", "Steps", "--declared-effects=a,a"),
                listOf("query", "--name", "Steps", "--declared-effects=a,,b"),
                listOf("query", "--name", "Steps", "--declared-effects=-a"),
                listOf("query", "--name", "Steps", "--declared-effects", "--declared-effects"),
                listOf("query", "--name", "Steps", "--retain=x"),
            )
            .forEach { assertTrue(parsePublicCliArguments(it) is Refinement.Rejected, it.toString()) }
    }

    private fun run(vararg argv: String): QueryRunRequest.Run {
        val canonical = (admission(arguments(query(*argv))) as Refinement.Refined).value.canonical
        return (canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
    }
}
