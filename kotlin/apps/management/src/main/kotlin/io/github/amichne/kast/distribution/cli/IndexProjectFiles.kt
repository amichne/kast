package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat

/** The files of one complete model, with the filtered text of those that hold more than the model. */
internal class IndexProjectFiles(
    val root: Path,
    private val system: Path,
    val names: Set<String>,
    private val filtered: Map<String, ByteArray>,
    /** The checkout of the import, when the Host recorded it. */
    val checkout: CheckoutEvidence?,
) {
    val project = IndexProject(root.toString(), digest())

    fun write(name: String, output: OutputStream) {
        val replacement = filtered[name]
        if (replacement != null) output.write(replacement)
        else Files.newInputStream(system.resolve(name), NOFOLLOW_LINKS).use { it.copyTo(output) }
    }

    private fun digest(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestOutputStream(OutputStream.nullOutputStream(), digest).use { output ->
            for (name in names.sorted()) {
                val size = filtered[name]?.size?.toLong() ?: Files.size(system.resolve(name))
                output.write("$name\u0000$size\u0000".toByteArray())
                write(name, output)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    fun projected(): Boolean = filtered.all { (name, expected) ->
        val path = system.resolve(name)
        Files.size(path) == expected.size.toLong() && Files.readAllBytes(path).contentEquals(expected)
    }
}
