package io.github.amichne.kast.cli.publicshell

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A line of a source file, numbered from 1, and the UTF-16 column of an offset within it. */
internal data class SitesPlace(val line: Int, val column: Int, val text: String)

/**
 * A source file numbered as Kast numbers its document: without a leading byte order mark, with each CRLF one newline,
 * and offsets in UTF-16 units. A file that Kast could number differently is not placed here, so Kast places its rows.
 */
internal class SitesSourceLines private constructor(private val lines: List<String>, private val starts: IntArray) {
    /** One past the newline that ends the last line; an offset at that position is still on the last line. */
    private val size: Int = if (lines.isEmpty()) 0 else starts.last() + lines.last().length + 1

    /** The line that holds [offset], or null when the offset lies outside the file or the file has no lines. */
    fun place(offset: Int): SitesPlace? {
        if (lines.isEmpty() || offset < 0 || offset > size) return null
        var low = 0
        var high = lines.lastIndex
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (starts[middle] <= offset) low = middle else high = middle - 1
        }
        return SitesPlace(low + 1, offset - starts[low], sitesLineText(lines[low]))
    }

    /** Line [number] without leading space, or null when the file has no such line. */
    fun text(number: Int): String? = lines.getOrNull(number - 1)?.let(::sitesLineText)

    /** True when line [number] exists and holds only spaces and tabs. */
    fun blank(number: Int): Boolean = lines.getOrNull(number - 1)?.all { it == ' ' || it == '\t' } == true

    /** True when the file holds a raw string or a text block, either of which can hold a blank line in its value. */
    val holdsRawString: Boolean by lazy { lines.any { RAW_STRING in it } }

    companion object {
        /**
         * Null for bytes that are not UTF-8 or for a carriage return outside a CRLF: Kast may number those differently,
         * so a guess here could move a site to another line.
         */
        fun of(bytes: ByteArray): SitesSourceLines? {
            val decoded =
                try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString()
                } catch (_: CharacterCodingException) {
                    return null
                }
            val text = decoded.removePrefix(BYTE_ORDER_MARK)
            val lines =
                if (text.isEmpty()) emptyList()
                else text.split('\n').let { if (text.endsWith('\n')) it.dropLast(1) else it }
            val normalized = lines.map { it.removeSuffix("\r") }
            if (normalized.any { '\r' in it }) return null
            val starts = IntArray(normalized.size)
            var position = 0
            normalized.forEachIndexed { index, line ->
                starts[index] = position
                position += line.length + 1
            }
            return SitesSourceLines(normalized, starts)
        }

        private const val BYTE_ORDER_MARK = "﻿"
        private const val RAW_STRING = "\"\"\""
    }
}

/** POSIX space in the C locale, which the recipe shell trimmed before a line became a site's text. */
private val leadingSpace = charArrayOf(' ', '\t', '\n', '\u000B', '\u000C', '\r')

/** A site's text: the line without leading space, and without control characters other than tab. */
private fun sitesLineText(line: String): String = line.trimStart(*leadingSpace).filterNot { it < ' ' && it != '\t' }
