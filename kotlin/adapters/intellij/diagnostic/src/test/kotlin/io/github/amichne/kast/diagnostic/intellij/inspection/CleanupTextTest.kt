package io.github.amichne.kast.diagnostic.intellij.inspection

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The arithmetic of a cleanup, which needs no IDE. */
class CleanupTextTest {
    @Test
    fun `the difference of two texts makes the second of the first`() {
        val texts = listOf("", "a", "aa", "aba", "class A()", "class A", "abcabc", "abc")
        for (before in texts) for (after in texts) {
            val made =
                when (val difference = textDifference(before, after)) {
                    TextDifference.None -> before
                    is TextDifference.Replaced -> before.withEdits(listOf(difference.edit))
                }
            assertEquals(after, made)
        }
    }

    @Test
    fun `two edits conflict when their order would decide the text`() {
        val cases =
            listOf(
                Triple(TextEdit(0, 2, ""), TextEdit(2, 4, ""), false),
                Triple(TextEdit(0, 3, ""), TextEdit(2, 4, ""), true),
                Triple(TextEdit(0, 2, ""), TextEdit(2, 2, "x"), true),
                Triple(TextEdit(2, 2, "x"), TextEdit(2, 2, "y"), true),
                Triple(TextEdit(2, 2, "x"), TextEdit(2, 2, "x"), false),
                Triple(TextEdit(0, 1, ""), TextEdit(2, 2, "x"), false),
            )
        for ((one, other, conflict) in cases) {
            assertEquals(conflict, one.conflictsWith(other), "$one $other")
            assertEquals(conflict, other.conflictsWith(one), "$other $one")
        }
    }

    @Test
    fun `equal edits of two inspections are made once`() {
        assertEquals("ad", "abcd".withEdits(listOf(TextEdit(1, 3, ""), TextEdit(1, 3, ""))))
    }

    @Test
    fun `the first of two overlapping edits is applied`() {
        val first = ProposedCleanup(1, "B", TextEdit(0, 3, ""))
        val second = ProposedCleanup(0, "A", TextEdit(2, 5, ""))
        assertEquals(
            mapOf(second to CleanupDecision.OVERLAPS, first to CleanupDecision.APPLIED),
            selectCleanups(listOf(second, first)) { true },
        )
    }

    @Test
    fun `an edit that breaks the file keeps out only itself`() {
        val good = ProposedCleanup(0, "Good", TextEdit(0, 1, ""))
        val bad = ProposedCleanup(1, "Mixed", TextEdit(2, 3, ""))
        val alsoGood = ProposedCleanup(2, "Mixed", TextEdit(4, 5, ""))
        assertEquals(
            mapOf(
                good to CleanupDecision.APPLIED,
                bad to CleanupDecision.BREAKS_COMPILATION,
                alsoGood to CleanupDecision.APPLIED,
            ),
            selectCleanups(listOf(good, bad, alsoGood)) { edits -> bad.edit !in edits },
        )
    }

    /** `import old` can go only with the call, and the edit of the call adds its import at the same place. */
    @Test
    fun `an edit takes the place of an overlapping one that breaks the file`() {
        val breaking = ProposedCleanup(0, "Deprecation", TextEdit(0, 3, ""))
        val working = ProposedCleanup(1, "Deprecation", TextEdit(2, 5, ""))
        assertEquals(
            mapOf(breaking to CleanupDecision.BREAKS_COMPILATION, working to CleanupDecision.APPLIED),
            selectCleanups(listOf(breaking, working)) { edits -> breaking.edit !in edits },
        )
    }

    @Test
    fun `a cleaned file keeps its byte order mark and its line ends`() {
        for (separator in listOf("\n", "\r\n", "\r")) for (mark in listOf("", "\uFEFF")) {
            val bytes = "${mark}a${separator}b$separator".toByteArray()
            val source = assertInstanceOf(SourceTextDecoding.Decoded::class.java, SourceText.decode(bytes)).source
            assertEquals("a\nb\n", source.text)
            val lineEnds = assertInstanceOf(LineEnds.Uniform::class.java, source.lineEnds)
            assertArrayEquals(bytes, source.encode(source.text, lineEnds))
        }
    }

    @Test
    fun `mixed line ends and other encodings are named`() {
        val mixed =
            assertInstanceOf(SourceTextDecoding.Decoded::class.java, SourceText.decode("a\r\nb\n".toByteArray()))
        assertEquals(LineEnds.Mixed, mixed.source.lineEnds)
        assertTrue(SourceText.decode(byteArrayOf(0xC3.toByte(), 0x28)) is SourceTextDecoding.NotUnicode)
    }
}
