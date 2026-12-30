package io.github.amichne.kast.diagnostic.intellij.inspection

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The line ends of a file. The IDE keeps only `\n` in its text, so this is what a write must bring back. */
internal sealed interface LineEnds {
    data class Uniform(val separator: String) : LineEnds

    data object Mixed : LineEnds
}

/** The text of one file as the IDE holds it, and what makes the exact bytes of the file from it. */
internal class SourceText private constructor(val text: String, val lineEnds: LineEnds, private val marked: Boolean) {
    /** The bytes that a file with [cleaned] has, with its byte order mark and line ends. */
    fun encode(cleaned: String, lineEnds: LineEnds.Uniform): ByteArray {
        val body = cleaned.replace("\n", lineEnds.separator)
        return (if (marked) BYTE_ORDER_MARK + body else body).toByteArray(Charsets.UTF_8)
    }

    companion object {
        /** `NotUnicode` when the bytes are no UTF-8 text, which is the one encoding of the Kotlin compiler. */
        fun decode(bytes: ByteArray): SourceTextDecoding =
            try {
                val raw =
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString()
                val body = raw.removePrefix(BYTE_ORDER_MARK)
                SourceTextDecoding.Decoded(
                    SourceText(
                        text = body.replace("\r\n", "\n").replace('\r', '\n'),
                        lineEnds = lineEnds(body),
                        marked = raw.startsWith(BYTE_ORDER_MARK),
                    )
                )
            } catch (_: CharacterCodingException) {
                SourceTextDecoding.NotUnicode
            }

        private fun lineEnds(body: String): LineEnds {
            val kinds = LINE_END.findAll(body).map { it.value }.toSet()
            return when (kinds.size) {
                0 -> LineEnds.Uniform("\n")
                1 -> LineEnds.Uniform(kinds.single())
                else -> LineEnds.Mixed
            }
        }

        private const val BYTE_ORDER_MARK = "\uFEFF"
        private val LINE_END = Regex("\r\n|\r|\n")
    }
}

internal sealed interface SourceTextDecoding {
    data class Decoded(val source: SourceText) : SourceTextDecoding

    data object NotUnicode : SourceTextDecoding
}
