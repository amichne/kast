package io.github.amichne.kast.runtime.hosted.lifecycle

import com.amazon.ion.IonException
import com.amazon.ion.IonReader
import com.amazon.ion.IonType
import com.amazon.ion.IonWriter
import com.amazon.ion.system.IonBinaryWriterBuilder
import com.amazon.ion.system.IonReaderBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import net.jpountz.lz4.LZ4Factory
import net.jpountz.lz4.LZ4FrameInputStream
import net.jpountz.xxhash.XXHashFactory

private const val LZ4_MAGIC = 0x184D2204

/**
 * IntelliJ stores the external model as Ion, optionally in an LZ4 frame, and reads either form. Paths appear as
 * strings, symbols, and struct field names; each one under the donor root moves. Everything else is copied value by
 * value.
 */
internal fun relocatedModel(bytes: ByteArray, relocation: GradleRootRelocation): ByteArray? {
    val compressed = bytes.size >= 4 && ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == LZ4_MAGIC
    return try {
        val input: InputStream =
            if (compressed) pureJavaLz4Frame(ByteArrayInputStream(bytes)) else ByteArrayInputStream(bytes)
        input.use { relocatedIon(it, relocation, bytes.size * 2) }
    } catch (_: IOException) {
        null
    } catch (_: IonException) {
        null
    }
}

/**
 * The pure-Java codecs, because the default ones extract a native library into the Host's temporary directory, and the
 * Host loads only libraries from its installed runtime.
 */
private fun pureJavaLz4Frame(input: InputStream): InputStream =
    LZ4FrameInputStream(input, LZ4Factory.safeInstance().safeDecompressor(), XXHashFactory.safeInstance().hash32())

private fun relocatedIon(input: InputStream, relocation: GradleRootRelocation, capacity: Int): ByteArray {
    val output = ByteArrayOutputStream(capacity)
    IonReaderBuilder.standard().build(input).use { reader ->
        IonBinaryWriterBuilder.standard().build(output).use { writer -> reader.copyTo(writer, relocation) }
    }
    return output.toByteArray()
}

private fun IonReader.copyTo(writer: IonWriter, relocation: GradleRootRelocation) {
    while (true) {
        val type = next() ?: return
        if (isInStruct) writer.setFieldName(relocation.text(fieldName))
        writer.setTypeAnnotations(*typeAnnotations)
        if (isNullValue) {
            writer.writeNull(type)
            continue
        }
        when (type) {
            IonType.STRING -> writer.writeString(relocation.text(stringValue()))
            IonType.SYMBOL -> writer.writeSymbol(relocation.text(stringValue()))
            IonType.BOOL -> writer.writeBool(booleanValue())
            IonType.INT -> writer.writeInt(bigIntegerValue())
            IonType.FLOAT -> writer.writeFloat(doubleValue())
            IonType.DECIMAL -> writer.writeDecimal(decimalValue())
            IonType.TIMESTAMP -> writer.writeTimestamp(timestampValue())
            IonType.CLOB -> writer.writeClob(newBytes())
            IonType.BLOB -> writer.writeBlob(newBytes())
            IonType.NULL -> writer.writeNull()
            IonType.LIST,
            IonType.SEXP,
            IonType.STRUCT -> {
                stepIn()
                writer.stepIn(type)
                copyTo(writer, relocation)
                stepOut()
                writer.stepOut()
            }
            IonType.DATAGRAM -> error("A reader never positions on a datagram")
        }
    }
}
