package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ScriptedFiles
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.bytes
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.inPlace
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.manifest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.named
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.path
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.refined
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ruleId
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.set
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.setId
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.withFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A rejected set file rejects only a `--declared-effects` selection it can block. */
class DeclaredEffectSetSelectionTest {
    @Test
    fun `a file whose set id is unknown blocks a named selection, because it can declare a named set`() {
        val broken = DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(path("a.json")))
        val files = ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow("a.json" to "{".toByteArray()))
        assertEquals(Refinement.Rejected(broken), DeclaredEffectSetIngress.load(files, named("acme-flow")))
        // The broken file rejects before the selection is applied, so an unknown id does not hide it.
        assertEquals(Refinement.Rejected(broken), DeclaredEffectSetIngress.load(files, named("nope")))
        val future = String(bytes(set())).replaceFirst("\"format\":2", "\"format\":7").toByteArray()
        assertEquals(
            Refinement.Rejected(
                DeclaredEffectSetFailure.UnknownFormat(CallbackEffectDocumentSource.EffectSet(path("a.json")))
            ),
            DeclaredEffectSetIngress.load(
                ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow("a.json" to future)),
                named("acme-flow"),
            ),
        )
    }

    @Test
    fun `a duplicate set id rejects only a selection that names the duplicated set`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                withFlow("a.json" to bytes(set()), "b.json" to bytes(set(version = 2))),
            )
        val duplicate =
            Refinement.Rejected(
                DeclaredEffectSetFailure.DuplicateSetId(setId("acme-steps"), path("a.json"), path("b.json"))
            )
        assertEquals(
            listOf("acme-flow"),
            refined(DeclaredEffectSetIngress.load(files, named("acme-flow"))).sets.map { it.id.value },
        )
        assertEquals(duplicate, DeclaredEffectSetIngress.load(files, named("acme-steps")))
        assertEquals(duplicate, DeclaredEffectSetIngress.load(files, named("acme-flow", "acme-steps")))
        assertEquals(duplicate, DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All))
    }

    @Test
    fun `a duplicate rule id rejects only a selection that names its set`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                withFlow("a.json" to bytes(set(id = "x", rules = listOf(inPlace("twice"), inPlace("twice"))))),
            )
        assertEquals(
            listOf("acme-flow"),
            refined(DeclaredEffectSetIngress.load(files, named("acme-flow"))).sets.map { it.id.value },
        )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.DuplicateRuleId(setId("x"), ruleId("twice"))),
            DeclaredEffectSetIngress.load(files, named("x")),
        )
    }

    @Test
    fun `a bare selection is blocked by every rejected file and a named one only by a file that can declare it`() {
        val flow = setId("acme-flow")
        val other = DeclaredEffectSetFileSubject.Identified(setId("acme-steps"))
        val cases =
            listOf(
                Triple(DeclaredEffectSetSelection.All, DeclaredEffectSetFileSubject.Unidentified, true),
                Triple(DeclaredEffectSetSelection.All, other, true),
                Triple(named("acme-flow"), DeclaredEffectSetFileSubject.Unidentified, true),
                Triple(named("acme-flow"), DeclaredEffectSetFileSubject.Identified(flow), true),
                Triple(named("acme-flow"), other, false),
            )
        for ((selection, subject, blocks) in cases) assertEquals(
            if (blocks) DeclaredEffectSetSelectionBlock.BLOCKS else DeclaredEffectSetSelectionBlock.SPARES,
            DeclaredEffectSetSelectionBlock.of(selection, subject),
            "$selection $subject",
        )
        val source = CallbackEffectDocumentSource.EffectSet(path("a.json"))
        val subjects =
            mapOf(
                DeclaredEffectSetFailure.Unreadable(source) to DeclaredEffectSetFileSubject.Unidentified,
                DeclaredEffectSetFailure.Oversized(source) to DeclaredEffectSetFileSubject.Unidentified,
                DeclaredEffectSetFailure.TooManyRules(source.path) to DeclaredEffectSetFileSubject.Unidentified,
                DeclaredEffectSetFailure.MalformedDocument(source) to DeclaredEffectSetFileSubject.Unidentified,
                DeclaredEffectSetFailure.UnknownFormat(source) to DeclaredEffectSetFileSubject.Unidentified,
                DeclaredEffectSetFailure.RetiredFormat(source) to DeclaredEffectSetFileSubject.Unidentified,
                DeclaredEffectSetFailure.DuplicateSetId(flow, path("a.json"), path("b.json")) to
                    DeclaredEffectSetFileSubject.Identified(flow),
                DeclaredEffectSetFailure.DuplicateRuleId(flow, ruleId("twice")) to
                    DeclaredEffectSetFileSubject.Identified(flow),
            )
        for ((failure, subject) in subjects) assertEquals(subject, failure.subject, "$failure")
    }
}
