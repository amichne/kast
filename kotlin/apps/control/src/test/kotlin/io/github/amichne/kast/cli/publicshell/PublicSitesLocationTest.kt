package io.github.amichne.kast.cli.publicshell

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PublicSitesLocationTest {
    private fun lines(text: String) = checkNotNull(SitesSourceLines.of(text.toByteArray()))

    @Test
    fun `an offset maps to its line, its UTF-16 column and the line without leading space`() {
        val source = lines("one\n  two()\nthree")
        assertEquals(SitesPlace(1, 0, "one"), source.place(0))
        assertEquals(SitesPlace(2, 4, "two()"), source.place(8))
        assertEquals(SitesPlace(3, 2, "three"), source.place(14))
        // One past the newline that would end the last line still places on that line, as the recipe shell did.
        assertEquals(SitesPlace(3, 6, "three"), source.place(18))
        assertNull(source.place(19))
        assertNull(source.place(-1))
    }

    @Test
    fun `site text keeps quotes, backslashes and inner tabs and drops other control characters`() {
        val source = lines("  say(\"a\\b\"\u0001)\t// \u001b[0m\n")
        assertEquals("say(\"a\\b\")\t// [0m", source.text(1))
    }

    @Test
    fun `a byte order mark is not counted and each CRLF is one newline`() {
        val source = lines("﻿a\r\n\tb\r\n")
        assertEquals(SitesPlace(1, 0, "a"), source.place(0))
        assertEquals(SitesPlace(2, 1, "b"), source.place(3))
        assertEquals("b", source.text(2))
        assertNull(source.text(3))
    }

    @Test
    fun `a supplementary character counts two UTF-16 units`() {
        val source = lines("val 😀 = Target")
        assertEquals(SitesPlace(1, 9, "val 😀 = Target"), source.place(9))
    }

    @Test
    fun `text Kast may number differently is not placed here`() {
        assertNull(SitesSourceLines.of("a\rb".toByteArray()))
        assertNull(SitesSourceLines.of(byteArrayOf(0x61, 0xC3.toByte())))
    }

    @Test
    fun `an empty file has no line`() {
        val source = lines("")
        assertNull(source.place(0))
        assertNull(source.text(1))
    }
}
