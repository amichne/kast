package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.ScriptedFiles
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.bytes
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.inPlace
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.manifest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.named
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.pack
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.packId
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.path
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.refined
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.ruleId
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFixtures.withFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A rejected pack file rejects only a `--packs` selection it can block. */
class CallbackEffectPackSelectionTest {
    @Test
    fun `a file whose pack id is unknown blocks a named selection, because it can declare a named pack`() {
        val broken = CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(path("a.json")))
        val files = ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow("a.json" to "{".toByteArray()))
        assertEquals(Refinement.Rejected(broken), CallbackEffectPackIngress.load(files, named("acme-flow")))
        // The broken file rejects before the selection is applied, so an unknown id does not hide it.
        assertEquals(Refinement.Rejected(broken), CallbackEffectPackIngress.load(files, named("nope")))
        val future = String(bytes(pack())).replaceFirst("\"format\":1", "\"format\":7").toByteArray()
        assertEquals(
            Refinement.Rejected(
                CallbackEffectPackFailure.UnknownFormat(CallbackEffectDocumentSource.Pack(path("a.json")))
            ),
            CallbackEffectPackIngress.load(
                ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow("a.json" to future)),
                named("acme-flow"),
            ),
        )
    }

    @Test
    fun `a duplicate pack id rejects only a selection that names the duplicated pack`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                withFlow("a.json" to bytes(pack()), "b.json" to bytes(pack(version = 2))),
            )
        val duplicate =
            Refinement.Rejected(
                CallbackEffectPackFailure.DuplicatePackId(packId("acme-steps"), path("a.json"), path("b.json"))
            )
        assertEquals(
            listOf("acme-flow"),
            refined(CallbackEffectPackIngress.load(files, named("acme-flow"))).packs.map { it.id.value },
        )
        assertEquals(duplicate, CallbackEffectPackIngress.load(files, named("acme-steps")))
        assertEquals(duplicate, CallbackEffectPackIngress.load(files, named("acme-flow", "acme-steps")))
        assertEquals(duplicate, CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All))
    }

    @Test
    fun `a duplicate rule id rejects only a selection that names its pack`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                withFlow("a.json" to bytes(pack(id = "x", rules = listOf(inPlace("twice"), inPlace("twice"))))),
            )
        assertEquals(
            listOf("acme-flow"),
            refined(CallbackEffectPackIngress.load(files, named("acme-flow"))).packs.map { it.id.value },
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.DuplicateRuleId(packId("x"), ruleId("twice"))),
            CallbackEffectPackIngress.load(files, named("x")),
        )
    }

    @Test
    fun `a bare selection is blocked by every rejected file and a named one only by a file that can declare it`() {
        val flow = packId("acme-flow")
        val other = CallbackEffectPackFileSubject.Identified(packId("acme-steps"))
        val cases =
            listOf(
                Triple(CallbackEffectPackSelection.All, CallbackEffectPackFileSubject.Unidentified, true),
                Triple(CallbackEffectPackSelection.All, other, true),
                Triple(named("acme-flow"), CallbackEffectPackFileSubject.Unidentified, true),
                Triple(named("acme-flow"), CallbackEffectPackFileSubject.Identified(flow), true),
                Triple(named("acme-flow"), other, false),
            )
        for ((selection, subject, blocks) in cases) assertEquals(
            if (blocks) CallbackEffectPackSelectionBlock.BLOCKS else CallbackEffectPackSelectionBlock.SPARES,
            CallbackEffectPackSelectionBlock.of(selection, subject),
            "$selection $subject",
        )
        val source = CallbackEffectDocumentSource.Pack(path("a.json"))
        val subjects =
            mapOf(
                CallbackEffectPackFailure.Unreadable(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.Oversized(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.TooManyRules(source.path) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.MalformedDocument(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.UnknownFormat(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.DuplicatePackId(flow, path("a.json"), path("b.json")) to
                    CallbackEffectPackFileSubject.Identified(flow),
                CallbackEffectPackFailure.DuplicateRuleId(flow, ruleId("twice")) to
                    CallbackEffectPackFileSubject.Identified(flow),
            )
        for ((failure, subject) in subjects) assertEquals(subject, failure.subject, "$failure")
    }
}
