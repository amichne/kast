package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.ValueFlowRead
import io.github.amichne.kast.relation.contract.ValueFlowSemantics
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueFlowTerminal
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueProducerSeedRead
import io.github.amichne.kast.relation.contract.ValueTransferKind

/**
 * Kotlin reads a Java getter by name or through property syntax, and K2 resolves both to the Java method. Neither is an
 * unresolved reference: the Java flow reads the field that a direct getter returns, and every other resolved member
 * stops with the reason it cannot be followed.
 */
class NativeJavaMemberFlowTest : NativePacketValueFixtureTest() {
    override val fixtureSdkName = "java-member-flow-jdk"

    fun testTheJavaFlowReadsTheFieldThatADirectGetterOrFinalFieldReturns() {
        val fixture = fixture()
        for (host in listOf("explicitFinal", "syntheticFinal", "fieldFinal")) {
            val steps = trace(fixture, host, ValueFlowSemantics.KOTLIN_JAVA_FORWARD_V2)
            val kinds = steps.flatMap { step -> step.transfers.map { it.kind } }
            assertEquals(host, 2, kinds.count { it == ValueTransferKind.FIELD_READ })
            assertTrue(host, ValueTransferKind.RETURN in kinds)
            assertEquals(host, emptyList<Any>(), steps.flatMap { it.obligations }.map { it.cause })
            assertTrue(host, steps.all { it.terminal == ValueFlowTerminal.SupportedDomainExhausted })
        }
    }

    fun testTheJavaFlowNamesWhyItStopsAtEveryOtherResolvedMember() {
        val fixture = fixture()
        val expected =
            mapOf(
                "explicitOpen" to ValueFlowUnsupportedCause.UNPROVEN_DISPATCH,
                "syntheticOpen" to ValueFlowUnsupportedCause.UNPROVEN_DISPATCH,
                "reassignable" to ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY,
                "computed" to ValueFlowUnsupportedCause.UNMODELED_CALL,
            )
        val actual = expected.mapValues { (host, _) ->
            trace(fixture, host, ValueFlowSemantics.KOTLIN_JAVA_FORWARD_V2)
                .flatMap { it.obligations }
                .map {
                    it.cause
                }
        }
        assertEquals(expected.mapValues { (_, cause) -> listOf(cause) }, actual)
    }

    fun testTheKotlinFlowStopsAtEachJavaMemberWithTheJavaBoundary() {
        val fixture = fixture()
        val hosts = listOf("explicitOpen", "syntheticOpen", "explicitFinal", "syntheticFinal", "fieldFinal", "computed")
        val actual = hosts.associateWith { host ->
            val steps = trace(fixture, host, ValueFlowSemantics.KOTLIN_FORWARD_V1)
            assertTrue(host, steps.flatMap { it.transfers }.none { it.kind == ValueTransferKind.FIELD_READ })
            steps.flatMap { it.obligations }.map { it.cause }
        }
        assertEquals(hosts.associateWith { listOf(ValueFlowUnsupportedCause.JAVA_BOUNDARY) }, actual)
    }

    private fun fixture() = packetFixture(SOURCES.keys.toList(), readSource = { SOURCES.getValue(it).toByteArray() })

    private fun trace(
        fixture: NativePacketValueFixture,
        host: String,
        semantics: ValueFlowSemantics,
    ): List<ValueFlowStep> {
        val producer = if (host.endsWith("Open")) "producer" else "crated"
        val run =
            ImpactBoundaryTrace(project, fixture, semantics)
                .run(fixture.selection(declaration(host), producer, declaration(producer)))
        assertTrue(run.summary(), run.seed is ValueProducerSeedRead.Seeded && run.reads.isNotEmpty())
        assertTrue(run.summary(), run.failures.isEmpty() && run.reads.all { it.read is ValueFlowRead.Observed })
        return run.reads.map { (it.read as ValueFlowRead.Observed).step }
    }

    private fun declaration(name: String) = PacketDeclaration(KOTLIN, "", name)

    private companion object {
        const val ROOT = "src/main/kotlin/fixture/members"
        const val KOTLIN = "$ROOT/MemberCases.kt"

        val SOURCES =
            mapOf(
                KOTLIN to
                    """
                    package fixture.members

                    fun producer(): Parcel = Parcel(Label("x"))

                    fun crated(): Crate = Crate(Label("x"))

                    fun explicitOpen(): String {
                        val parcel = producer()
                        return parcel.getLabel().text
                    }

                    fun syntheticOpen(): String {
                        val parcel = producer()
                        return parcel.label.text
                    }

                    fun explicitFinal(): String {
                        val crate = crated()
                        return crate.getLabel().text
                    }

                    fun syntheticFinal(): String {
                        val crate = crated()
                        return crate.label.text
                    }

                    fun fieldFinal(): String {
                        val crate = crated()
                        return crate.tag.text
                    }

                    fun reassignable(): Label {
                        val crate = crated()
                        return crate.note
                    }

                    fun computed(): String {
                        val crate = crated()
                        return crate.describe()
                    }
                    """
                        .trimIndent(),
                "$ROOT/Parcel.java" to
                    """
                    package fixture.members;

                    public class Parcel {
                        private final Label label;

                        public Parcel(Label label) { this.label = label; }

                        public Label getLabel() { return label; }
                    }
                    """
                        .trimIndent(),
                "$ROOT/Crate.java" to
                    """
                    package fixture.members;

                    public final class Crate {
                        public final Label tag;
                        private final Label label;
                        private Label note;

                        public Crate(Label label) {
                            this.label = label;
                            this.tag = label;
                            this.note = label;
                        }

                        public Label getLabel() { return this.label; }

                        public Label getNote() { return note; }

                        public String describe() { return label.getText() + "!"; }
                    }
                    """
                        .trimIndent(),
                "$ROOT/Label.java" to
                    """
                    package fixture.members;

                    public final class Label {
                        private final String text;

                        public Label(String text) { this.text = text; }

                        public String getText() { return text; }
                    }
                    """
                        .trimIndent(),
            )
    }
}
