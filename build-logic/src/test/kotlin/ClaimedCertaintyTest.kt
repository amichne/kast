import conventions.closedflow.ClosedFlowGuard
import conventions.closedflow.ClosedFlowSource
import conventions.closedflow.ClosedFlowViolation
import conventions.closedflow.OpenFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ClaimedCertaintyTest {
    @ParameterizedTest
    @ValueSource(
        strings =
            [
                // The two defects that reached users.
                "fun f(a: Any): Coverage = when (a) { " +
                    "is String -> Coverage.Incomplete(1); else -> Coverage.Exhaustive }",
                "fun f(a: String?): Receiver = a?.let { Receiver.Classes(it) } ?: Receiver.NoMembers",
                // A cast that fails does not say what the value was.
                "fun f(a: Any): Receiver { val b = " +
                    "a as? String ?: return Receiver.NoMembers; return Receiver.Classes(b) }",
                "fun f(a: Any): Receiver = if (a is String) Receiver.Classes(a) else Receiver.NoMembers",
                "fun f(a: Any): Coverage = " +
                    "if (a is String || a is Int) Coverage.Incomplete(1) else Coverage.Exhaustive",
                "fun f(a: String?): Receiver = if (a != " +
                    "null && ready) Receiver.Classes(a) else { log(); Receiver.NoMembers }",
                // The last branch after two tests also takes the case that nobody thought of.
                "fun f(): Coverage = when { a -> Coverage.Incomplete(1); " +
                    "b -> Coverage.Incomplete(2); else -> Coverage.Exhaustive }",
                "fun f(): Coverage = " +
                    "if (a) Coverage.Incomplete(1) else if (b) Coverage.Incomplete(2) else Coverage.Exhaustive",
                "fun f(): Coverage = if (a) Coverage.Incomplete(1) else { " +
                    "if (b) Coverage.Incomplete(2) else Coverage.Exhaustive }",
                "fun f(): Coverage = when { a, b -> Coverage.Incomplete(1); else -> return Coverage.Exhaustive }",
                // The state is below its closed type through an open class.
                "fun f(a: String?): Coverage = a?.let { Coverage.Incomplete(1) } ?: Full",
                // The state can carry data, come from a factory, or be an enum entry.
                "fun f(a: String?): Reply = a?.let { Reply.Rejected } ?: Reply.Complete(rows)",
                "fun f(a: String?): Receiver = a?.let { Receiver.Unproven } ?: Receiver.Classes.of(rows)",
                "fun f(a: Int): Peer = when (a) { 1 -> Peer.EXITED; else -> Peer.LIVE }",
                "import kast.Coverage.Exhaustive as Done\n" +
                    "fun f(a: String?): Coverage = a?.let { Coverage.Incomplete(1) } ?: Done",
                "import kast.Coverage.*\nfun f(a: String?): Coverage = a?.let { Incomplete(1) } ?: Exhaustive",
            ]
    )
    fun `a fallback that gives a definite answer is counted`(code: String) {
        assertEquals(listOf(OpenFlow.CLAIMS_CERTAINTY), forms(code))
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                // The fallback gives the doubt or a refusal.
                "fun f(a: Any): Coverage = when (a) { " +
                    "is String -> Coverage.Exhaustive; else -> Coverage.Incomplete(1) }",
                "fun f(a: String?): Reply = a?.let { Reply.Complete(it) } ?: Reply.Rejected",
                "fun f(a: String?): Receiver = a?.let { Receiver.Classes(it) } ?: Receiver.Unresolved.Hidden",
                // Each branch has a test that names it.
                "fun f(a: List<Int>): Coverage = if (a.isEmpty()) Coverage.Exhaustive else Coverage.Incomplete(a.size)",
                "fun f(a: List<Int>): Coverage = if (a.any()) Coverage.Incomplete(a.size) else Coverage.Exhaustive",
                "fun f(a: String?): Receiver = when (a) { null -> Receiver.NoMembers; else -> Receiver.Classes(a) }",
                "fun f(a: String?): Receiver = if (a == null) Receiver.NoMembers else Receiver.Classes(a)",
                // A type that has no state for doubt, and no refusal beside a certain state, has nothing better to
                // give.
                "fun f(a: String?): Extent = a?.let { Extent.Depth(it) } ?: Extent.Exhaustive",
                "fun f(a: Any): Fault = when (a) { is String -> Fault.VERSION_UNSUPPORTED; else -> Fault.CORRUPT }",
                // A call on the result of a call can have any type.
                "fun f(a: String?): Any = a ?: Coverage.Exhaustive.toString().length",
                // A property or a function of a state gives another value.
                "fun f(a: String?): String = a ?: Peer.LIVE.name",
                "fun f(a: String?): String = a ?: Peer.LIVE.toString()",
                "fun f(a: String?): String = a ?: Coverage.Exhaustive.toString()",
            ]
    )
    fun `a fallback that names its evidence or its doubt is not counted`(code: String) {
        assertEquals(emptyList<OpenFlow>(), forms(code))
    }

    @Test
    fun `a claim in test source is not counted`() {
        val claim = "fun f(a: String?): Receiver = a?.let { Receiver.Classes(it) } ?: Receiver.NoMembers"
        assertEquals(emptyList<OpenFlow>(), forms(claim, "module/src/test/kotlin/Fixture.kt"))
    }

    @Test
    fun `a type in test source does not change a type of the product`() {
        val product =
            "package kast\nenum class Link { UP, DOWN }\n" +
                "fun f(a: String?): Link = a?.let { Link.DOWN } ?: Link.UP"
        val test = "package kast\nprivate enum class Link { UP, UNPROVEN }"
        val sources =
            listOf(
                ClosedFlowSource("module/src/main/kotlin/Link.kt", product),
                ClosedFlowSource("module/src/test/kotlin/Link.kt", test),
            )
        assertEquals(emptyList<ClosedFlowViolation>(), ClosedFlowGuard().verify(sources, ""))
    }

    private fun forms(code: String, path: String = "module/src/main/kotlin/Fixture.kt"): List<OpenFlow> =
        ClosedFlowGuard()
            .verify(
                listOf(
                    ClosedFlowSource("other/src/main/kotlin/States.kt", STATES),
                    ClosedFlowSource(path, "package kast\n$code"),
                ),
                "",
            )
            .filterIsInstance<ClosedFlowViolation.Added>()
            .flatMap { added -> added.found.map { it.form } }

    private companion object {
        /** The states are in another file, because one scan reads the whole repository. */
        const val STATES =
            """
            package kast
            sealed interface Coverage {
                data object Exhaustive : Coverage
                data class Incomplete(val gaps: Int) : Coverage
            }
            sealed interface Receiver {
                data class Classes(val names: String) : Receiver { companion object { fun of(name: String) = Classes(name) } }
                data object NoMembers : Receiver
                data object Unproven : Receiver
                sealed interface Unresolved : Receiver { data object Hidden : Unresolved }
            }
            sealed interface Reply { data class Complete(val rows: String) : Reply; data object Rejected : Reply }
            sealed interface Extent { data object Exhaustive : Extent; data class Depth(val value: String) : Extent }
            abstract class Known : Coverage
            object Full : Known()
            enum class Peer { LIVE, EXITED, UNPROVEN }
            enum class Fault { VERSION_UNSUPPORTED, CORRUPT }
            """
    }
}
