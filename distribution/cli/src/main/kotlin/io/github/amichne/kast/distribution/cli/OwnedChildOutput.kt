package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.CliOutputFailure
import io.github.amichne.kast.distribution.contract.configuration.CliOutputFormat
import io.github.amichne.kast.distribution.output.cliOutputRejection
import io.github.amichne.kast.distribution.output.renderCliOutput
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException

internal sealed interface OwnedChildOutput {
    data object Inherited : OwnedChildOutput

    /**
     * The child's standard output and standard error both reach this process's standard error. A service executable
     * ends its diagnostics with its failure document, so the last nonempty line is kept, up to [LAST_LINE_BYTES].
     */
    class Diagnostics : OwnedChildOutput {
        private val last = LastLine()

        val lastLine: String?
            get() = last.text

        fun forward(child: Process): ChildOutputDelivery =
            try {
                child.outputStream.close()
                val buffer = ByteArray(BUFFER_BYTES)
                var read = child.inputStream.read(buffer)
                while (read >= 0) {
                    System.err.write(buffer, 0, read)
                    for (index in 0 until read) last.accept(buffer[index])
                    read = child.inputStream.read(buffer)
                }
                System.err.flush()
                last.end()
                ChildOutputDelivery.Delivered
            } catch (_: IOException) {
                ChildOutputDelivery.Rejected.IO
            }

        private companion object {
            const val BUFFER_BYTES = 8192
        }
    }

    data class Document(val format: CliOutputFormat) : OwnedChildOutput

    class Capture : OwnedChildOutput {
        var result: CapturedChildOutput = CapturedChildOutput.Pending
            private set

        fun read(child: Process): ChildOutputDelivery =
            try {
                child.outputStream.close()
                val bytes = child.inputStream.readNBytes(MAXIMUM_CAPTURE_BYTES + 1)
                if (bytes.size > MAXIMUM_CAPTURE_BYTES) {
                    result = CapturedChildOutput.Rejected.LIMIT
                    ChildOutputDelivery.Rejected.IO
                } else {
                    result = CapturedChildOutput.Read(bytes.decodeToString(throwOnInvalidSequence = true))
                    ChildOutputDelivery.Delivered
                }
            } catch (_: CharacterCodingException) {
                result = CapturedChildOutput.Rejected.ENCODING
                ChildOutputDelivery.Rejected.ENCODING
            } catch (_: IOException) {
                result = CapturedChildOutput.Rejected.IO
                ChildOutputDelivery.Rejected.IO
            }
    }
}

/** The last nonempty line of a byte stream. A line longer than [LIMIT] bytes is no line. */
internal class LastLine {
    private val line = java.io.ByteArrayOutputStream()
    private var overflow = false

    var text: String? = null
        private set

    fun accept(byte: Byte) {
        when {
            byte == NEWLINE -> end()
            line.size() < LIMIT -> line.write(byte.toInt())
            else -> overflow = true
        }
    }

    fun end() {
        if (line.size() > 0 || overflow) text = if (overflow) null else line.toString(Charsets.UTF_8)
        line.reset()
        overflow = false
    }

    private companion object {
        const val LIMIT = 4096
        const val NEWLINE = '\n'.code.toByte()
    }
}

internal sealed interface CapturedChildOutput {
    data object Pending : CapturedChildOutput

    enum class Rejected : CapturedChildOutput {
        LIMIT,
        ENCODING,
        IO,
    }

    data class Read(val text: String) : CapturedChildOutput
}

private const val MAXIMUM_CAPTURE_BYTES = 1_048_576

internal sealed interface ChildOutputDelivery {
    data object Delivered : ChildOutputDelivery

    @Suppress("MagicNumber") // Published process exit codes.
    enum class Rejected(val exit: Int) : ChildOutputDelivery {
        IO(5),
        ENCODING(6),
    }
}

/** Only the installer result uses this adapter. Semantic children own their own presentation. */
internal fun deliverOwnedChildOutput(child: Process, output: OwnedChildOutput): ChildOutputDelivery =
    when (output) {
        OwnedChildOutput.Inherited -> ChildOutputDelivery.Delivered
        is OwnedChildOutput.Diagnostics -> output.forward(child)
        is OwnedChildOutput.Document -> deliverChildDocument(child, output.format)
        is OwnedChildOutput.Capture -> output.read(child)
    }

private fun deliverChildDocument(child: Process, format: CliOutputFormat): ChildOutputDelivery =
    try {
        val bytes = child.inputStream.readNBytes(MAXIMUM_CHILD_OUTPUT_BYTES + 1)
        when {
            bytes.isEmpty() -> ChildOutputDelivery.Delivered
            bytes.size > MAXIMUM_CHILD_OUTPUT_BYTES -> rejectChildLimit(format)
            else -> publishChildDocument(bytes.decodeToString(throwOnInvalidSequence = true), format)
        }
    } catch (_: CharacterCodingException) {
        rejectChildEncoding(format)
    } catch (_: IOException) {
        ChildOutputDelivery.Rejected.IO
    }

private fun publishChildDocument(document: String, format: CliOutputFormat): ChildOutputDelivery =
    when (val rendered = renderCliOutput(document, format)) {
        is Refinement.Refined -> {
            System.out.println(rendered.value)
            System.out.flush()
            if (System.out.checkError()) ChildOutputDelivery.Rejected.IO else ChildOutputDelivery.Delivered
        }
        is Refinement.Rejected -> rejectChildEncoding(format)
    }

private fun rejectChildEncoding(format: CliOutputFormat): ChildOutputDelivery {
    System.out.println(cliOutputRejection(CliOutputFailure.OUTPUT_ENCODING_REJECTED, format))
    return ChildOutputDelivery.Rejected.ENCODING
}

private fun rejectChildLimit(format: CliOutputFormat): ChildOutputDelivery {
    System.out.println(cliOutputRejection(CliOutputFailure.OUTPUT_LIMIT_EXCEEDED, format))
    return ChildOutputDelivery.Rejected.IO
}

private const val MAXIMUM_CHILD_OUTPUT_BYTES = 16_777_216
