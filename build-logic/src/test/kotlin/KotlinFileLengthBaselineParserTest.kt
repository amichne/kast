import conventions.KotlinFileBudget
import conventions.KotlinFileLengthBaseline
import conventions.KotlinFileLengthBaseline.StaleRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class KotlinFileLengthBaselineParserTest {
    @Test
    fun `only normalized relative Kotlin source paths are admitted`() {
        listOf(
                "/Source.kt",
                "../Source.kt",
                "a/../Source.kt",
                "./Source.kt",
                "a//Source.kt",
                "a\\Source.kt",
                "C:/Source.kt",
                "Source.java",
            )
            .forEach { path ->
                assertEquals(
                    KotlinFileLengthBaseline.Admission.Rejected(KotlinFileLengthBaseline.Failure.INVALID_PATH, 1),
                    KotlinFileLengthBaseline.parse(listOf("$path\t400")),
                    path,
                )
            }
    }

    @Test
    fun `limits must be canonical positive integers`() {
        listOf("0", "-1", "0400", "+400", " 400", "2147483648").forEach { limit ->
            assertEquals(
                KotlinFileLengthBaseline.Admission.Rejected(KotlinFileLengthBaseline.Failure.INVALID_LIMIT, 1),
                KotlinFileLengthBaseline.parse(listOf("Source.kt\t$limit")),
                limit,
            )
        }
    }

    @Test
    fun `comments are ignored and only recorded paths receive allowances`() {
        val accepted =
            assertInstanceOf(
                KotlinFileLengthBaseline.Admission.Accepted::class.java,
                KotlinFileLengthBaseline.parse(listOf("# reviewed debt", "", "a/Existing.kt\t500", "a/Small.kt\t100")),
            )
        assertEquals(500, accepted.baseline.limitFor("a/Existing.kt", 400))
        assertEquals(400, accepted.baseline.limitFor("b/Existing.kt", 400))
        assertEquals(400, accepted.baseline.limitFor("a/Small.kt", 400))
    }

    @Test
    fun `extra columns fail at their physical line number`() {
        assertEquals(
            KotlinFileLengthBaseline.Admission.Rejected(KotlinFileLengthBaseline.Failure.INVALID_ROW, 2),
            KotlinFileLengthBaseline.parse(listOf("# heading", "Source.kt\t400\textra")),
        )
    }

    @Test
    fun `a row that permits more than its file needs is stale`() {
        val main = "a/src/main/kotlin/Source.kt"
        val test = "a/src/test/kotlin/SourceTest.kt"

        fun stale(recorded: Int, path: String, lines: Map<String, Int>): List<StaleRow> =
            assertInstanceOf(
                    KotlinFileLengthBaseline.Admission.Accepted::class.java,
                    KotlinFileLengthBaseline.parse(listOf("$path\t$recorded")),
                )
                .baseline
                .staleRows(lines)

        assertEquals(emptyList<StaleRow>(), stale(401, main, mapOf(main to 401)))
        // Growth has its own check, with the source of one module as its input.
        assertEquals(emptyList<StaleRow>(), stale(401, main, mapOf(main to 402)))
        assertEquals(listOf(StaleRow.Loose(main, 402, 401)), stale(402, main, mapOf(main to 401)))
        assertEquals(
            listOf(StaleRow.WithinBudget(main, 400, KotlinFileBudget.PRODUCTION)),
            stale(401, main, mapOf(main to 400)),
        )
        assertEquals(
            listOf(StaleRow.WithinBudget(test, 401, KotlinFileBudget.TEST)),
            stale(401, test, mapOf(test to 401)),
        )
        assertEquals(listOf(StaleRow.Unmatched(main)), stale(401, main, emptyMap()))
    }
}
