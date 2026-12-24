import conventions.closedflow.ClosedFlowBaselineFailure
import conventions.closedflow.ClosedFlowGuard
import conventions.closedflow.ClosedFlowSource
import conventions.closedflow.ClosedFlowViolation
import conventions.closedflow.OpenFlow
import conventions.closedflow.OpenFlow.ASSUMES_TYPE
import conventions.closedflow.OpenFlow.DISCARDS_REASON
import conventions.closedflow.OpenFlow.DROPS_OUTCOME
import conventions.closedflow.OpenFlow.ERASES_OUTCOME
import conventions.closedflow.OpenFlow.ESCAPES_CLOSURE
import conventions.closedflow.OpenFlow.HIDES_RULES
import conventions.closedflow.OpenFlow.NESTED_IN_EXPRESSION
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class ClosedFlowGuardTest {
    @ParameterizedTest(name = "{1} in {0}")
    @MethodSource("forms")
    fun `each form is classified by its position and its value`(code: String, expected: List<OpenFlow>) {
        assertEquals(
            expected,
            verify(code).filterIsInstance<ClosedFlowViolation.Added>().flatMap { added -> added.found.map { it.form } },
        )
    }

    @Test
    fun `the recorded count passes, one more fails, and one fewer is stale`() {
        val one = "fun f(a: Int?): Int? { val x = a ?: return null; return x }"
        val two = "$one\nfun g(a: Int?): Int? { val x = a ?: return null; return x }"
        val row = "$PATH\tDISCARDS_REASON\t"
        assertEquals(emptyList<ClosedFlowViolation>(), verify(one, "# debt\n\n${row}1\n"))
        val added = verify(two, "${row}1").filterIsInstance<ClosedFlowViolation.Added>().single()
        assertEquals(1 to listOf(1, 2), added.allowed to added.found.map { it.line })
        assertEquals(listOf(ClosedFlowViolation.Stale(PATH, DISCARDS_REASON, 2, 1)), verify(one, "${row}2"))
        assertEquals(
            listOf(ClosedFlowViolation.Stale(PATH, DISCARDS_REASON, 1, 0)),
            ClosedFlowGuard().verify(emptyList(), "${row}1"),
        )
    }

    @Test
    fun `a cast or a discard in test source is not counted, and a broad suppression is`() {
        val code = "@Suppress(\"all\") fun f(a: Any) { val _ = a as String }"
        val forms = { path: String ->
            ClosedFlowGuard()
                .verify(listOf(ClosedFlowSource(path, code)), "")
                .filterIsInstance<ClosedFlowViolation.Added>()
                .map { it.form }
                .toSet()
        }
        assertEquals(setOf(HIDES_RULES, DROPS_OUTCOME, ASSUMES_TYPE), forms("contest/src/main/kotlin/Latest.kt"))
        listOf("a/src/test/kotlin/F.kt", "a/src/testFixtures/kotlin/F.kt", "a/src/nativeTest/kotlin/F.kt", "fixtures/F.kt")
            .forEach { path -> assertEquals(setOf(HIDES_RULES), forms(path), path) }
    }

    @Test
    fun `an invalid baseline or source is rejected instead of passing`() {
        val rows =
            mapOf(
                "$PATH DISCARDS_REASON 1" to ClosedFlowBaselineFailure.INVALID_ROW,
                "../Escape.kt\tDISCARDS_REASON\t1" to ClosedFlowBaselineFailure.INVALID_PATH,
                "$PATH\tANYTHING\t1" to ClosedFlowBaselineFailure.UNKNOWN_FORM,
                "$PATH\tDISCARDS_REASON\t0" to ClosedFlowBaselineFailure.INVALID_COUNT,
            )
        rows.forEach { (row, reason) ->
            assertEquals(listOf(ClosedFlowViolation.InvalidBaseline(1, reason)), verify("", row))
        }
        val row = "$PATH\tDISCARDS_REASON\t1"
        assertEquals(
            listOf(ClosedFlowViolation.InvalidBaseline(2, ClosedFlowBaselineFailure.DUPLICATE_ROW)),
            verify("", "$row\n$row"),
        )
        assertEquals(listOf(ClosedFlowViolation.MalformedSource(PATH, 1)), verify("fun broken( {"))
    }

    private fun verify(code: String, baseline: String = "") =
        ClosedFlowGuard().verify(listOf(ClosedFlowSource(PATH, code)), baseline)

    companion object {
        private const val PATH = "module/src/main/kotlin/Fixture.kt"

        @JvmStatic
        fun forms(): List<Arguments> =
            listOf(
                    // A named outcome keeps its reason.
                    "fun f(a: Int?): R { val x = a ?: return Absent; return Ok(x) }" to emptyList(),
                    "fun f(a: Int?): R { val x = a ?: return Rejected(NOT_FOUND); return Ok(x) }" to emptyList(),
                    "fun f(r: R): R { val x = when (r) { is Ok -> r.v; Absent -> return Absent }; return Ok(x) }" to
                        emptyList(),
                    "fun f(a: Int?): R { var x = 0; x = a ?: return Absent; return Ok(x) }" to emptyList(),
                    // A statement that ends its own function, lambda, or loop is local.
                    "fun f(a: Int?): Int? { if (a == null) return null; return a }" to emptyList(),
                    "fun f(a: List<Int?>) = a.map { val x = it ?: return@map Absent; Ok(x) }" to emptyList(),
                    "fun f(a: List<Int?>) = a.map(fun(b: Int?): R { val x = b ?: return Absent; return Ok(x) })" to
                        emptyList(),
                    "fun f(a: List<Int?>) = a.map m@{ val x = it ?: return@m Absent; Ok(x) }" to emptyList(),
                    "fun f(a: List<Int?>) = a.fold(0, { sum, b -> if (b == null) return@fold sum; sum + b })" to
                        emptyList(),
                    "fun f(a: List<Int>): Int { for (x in a) { if (x > 1) break }; return 1 }" to emptyList(),
                    "fun f(a: List<Int>) = a.forEach { for (x in 0..it) { if (x > 1) continue } }" to emptyList(),
                    "fun f(r: R): R { return when (r) { is Ok -> { if (r.v > 1) return Absent; r }; Absent -> r } }" to
                        emptyList(),
                    // The fallback has no reason.
                    "fun f(a: Int?): Int? { val x = a ?: return null; return x }" to listOf(DISCARDS_REASON),
                    "fun f(a: Int?) { val x = a ?: return; println(x) }" to listOf(DISCARDS_REASON),
                    "fun f(a: Int?): Boolean { val x = a ?: return false; return x > 1 }" to listOf(DISCARDS_REASON),
                    "fun f(a: Int?): Int { val x = a ?: return -1; return x }" to listOf(DISCARDS_REASON),
                    "fun f(a: Int?): List<Int> { val x = a ?: return emptyList(); return listOf(x) }" to
                        listOf(DISCARDS_REASON),
                    "fun f(a: Int?): String { val x = a ?: return \"\"; return \"\$x\" }" to listOf(DISCARDS_REASON),
                    "fun f(r: R): Int? { val x = when (r) { is Ok -> r.v; Absent -> return null }; return x }" to
                        listOf(DISCARDS_REASON),
                    "fun f(a: Int?): Int? { var x = 0; x = a ?: return null; return x }" to listOf(DISCARDS_REASON),
                    // The jump leaves the middle of an expression.
                    "fun f(a: Int?): R = Ok(g(a ?: return Absent))" to listOf(NESTED_IN_EXPRESSION),
                    "fun f(a: String?): R { val n = (a ?: return Absent).length; return Ok(n) }" to
                        listOf(NESTED_IN_EXPRESSION),
                    "fun f(a: Boolean?): R { if (a ?: return Absent) println(); return Absent }" to
                        listOf(NESTED_IN_EXPRESSION),
                    // The jump leaves a lambda.
                    "fun f(a: List<Int?>): R { a.forEach { it ?: return Absent }; return Ok(1) }" to
                        listOf(ESCAPES_CLOSURE),
                    "fun f(a: Int?): R { a?.let { return Ok(it) }; return Absent }" to listOf(ESCAPES_CLOSURE),
                    "fun f(a: List<List<Int>>) = a.forEach o@{ b -> b.forEach { if (it > 1) return@o } }" to
                        listOf(ESCAPES_CLOSURE),
                    "fun f(a: List<Int>) { for (x in a) { x.let { if (it > 1) break } } }" to listOf(ESCAPES_CLOSURE),
                    "fun f(a: List<Int>): R { a.map { return@map when { it > 1 -> return Absent; else -> it } }; return Absent }" to
                        listOf(ESCAPES_CLOSURE),
                    // The adapter loses the failure before a caller can see it.
                    "fun <T> Refinement<T, *>.valueOrNull(): T? = (this as? Refined)?.value" to listOf(ERASES_OUTCOME),
                    "fun <T> erase(r: Refinement<T, *>): T? = null" to listOf(ERASES_OUTCOME),
                    "fun <T, F> Refinement<T, F>.same(): Refinement<T, F> = this" to emptyList(),
                    // An explicit discard satisfies the compiler and still hides the result.
                    "fun f() { val _ = parse(1) }" to listOf(DROPS_OUTCOME),
                    "fun f() { if (ready) { val _ = parse(1) } }" to listOf(DROPS_OUTCOME),
                    "fun f() { val (_, b) = pair(); println(b) }" to emptyList(),
                    // The compiler accepts a downcast that can fail.
                    "fun f(a: Any): String = a as String" to listOf(ASSUMES_TYPE),
                    "fun f(a: Any): String? = a as? String" to emptyList(),
                    // A suppression that names one rule shows its cost. Any other form hides rules.
                    "@Suppress(\"LongMethod\", \"MagicNumber\") fun f() = 1" to emptyList(),
                    "@file:Suppress(\"MagicNumber\") // Protocol constants." to emptyList(),
                    "@Suppress(\"unused\", \"UNCHECKED_CAST\") fun f() = 1" to emptyList(),
                    "@Suppress(\"unchecked_cast\") fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(\"Unchecked_Cast\") fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(\"all\") fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(\"LongMethod\", \"WARNINGS\") fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(\"potential-bugs\") fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(\"detekt:style:MagicNumber\") fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(ID) fun f() = 1" to listOf(HIDES_RULES),
                    "@Suppress(names = [\"MagicNumber\"]) fun f() = 1" to listOf(HIDES_RULES),
                    "@kotlin.Suppress(\"MagicNumber\") fun f() = 1" to listOf(HIDES_RULES),
                    "@file:Suppress(\"all\")" to listOf(HIDES_RULES),
                    "import kotlin.Suppress as Quiet" to listOf(HIDES_RULES),
                    "typealias Quiet = kotlin.Suppress" to listOf(HIDES_RULES),
                )
                .map { (code, expected) -> Arguments.of(code, expected) }
    }
}
