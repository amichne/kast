package io.github.amichne.kast.distribution.contract.gradle

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A klib that an import wrote below [CHECKOUT_DIRECTORY]. The model names it, and only an import can make it, so the
 * Host keeps a copy in [KEPT_DIRECTORY] of the project's private `.idea` for a model that travels. The IDE recognizes
 * the file by its size and by [modifiedMillis].
 */
@Serializable
data class ImportedLibrary(val file: ImportedLibraryFile, val sha256: String, val modifiedMillis: Long) {
    companion object {
        /** Where the Kotlin Gradle plugin writes the common source sets of multiplatform libraries, below the root. */
        const val CHECKOUT_DIRECTORY: String = ".kotlin/metadata/kotlinTransformedMetadataLibraries"
        const val KEPT_DIRECTORY: String = "kast-libraries"
    }
}

/** The plain ASCII name of a klib, so that each file system has it and no record names another directory. */
@Serializable(with = ImportedLibraryFileSerializer::class)
class ImportedLibraryFile private constructor(val name: String) {
    override fun equals(other: Any?): Boolean = other is ImportedLibraryFile && other.name == name

    override fun hashCode(): Int = name.hashCode()

    override fun toString(): String = name

    companion object {
        private val PLAIN_KLIB = Regex("[!-~&&[^./\\\\]][ -~&&[^/\\\\]]*\\.klib")

        fun parse(name: String): ImportedLibraryFileAdmission =
            if (PLAIN_KLIB.matches(name)) ImportedLibraryFileAdmission.Admitted(ImportedLibraryFile(name))
            else ImportedLibraryFileAdmission.OtherFile
    }
}

sealed interface ImportedLibraryFileAdmission {
    data class Admitted(val file: ImportedLibraryFile) : ImportedLibraryFileAdmission

    data object OtherFile : ImportedLibraryFileAdmission
}

internal object ImportedLibraryFileSerializer : KSerializer<ImportedLibraryFile> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("ImportedLibraryFile", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ImportedLibraryFile) = encoder.encodeString(value.name)

    override fun deserialize(decoder: Decoder): ImportedLibraryFile =
        when (val admitted = ImportedLibraryFile.parse(decoder.decodeString())) {
            is ImportedLibraryFileAdmission.Admitted -> admitted.file
            ImportedLibraryFileAdmission.OtherFile -> throw SerializationException("Not the plain name of a klib")
        }
}
