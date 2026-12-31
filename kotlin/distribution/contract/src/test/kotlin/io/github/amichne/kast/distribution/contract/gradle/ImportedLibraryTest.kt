package io.github.amichne.kast.distribution.contract.gradle

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ImportedLibraryTest {
    @Test
    fun `a record names only a klib in its own directory`() {
        val name = "org.jetbrains.kotlin-kotlin-stdlib-8OovyZ-commonMain-Tv_SHg.klib"
        val file = Json.decodeFromString<ImportedLibraryFile>(Json.encodeToString(name))
        assertEquals(name, file.name)
        assertEquals(Json.encodeToString(name), Json.encodeToString(file))
        for (other in
            listOf(
                "../lib.klib",
                "a/lib.klib",
                "a\\lib.klib",
                "..klib",
                ".klib",
                "lib.jar",
                "",
                "a\u0000.klib",
                "\u00e9.klib",
                "a\ud800.klib",
            )) assertThrows(
            SerializationException::class.java,
            {
                Json.decodeFromString<ImportedLibraryFile>(Json.encodeToString(other))
            },
            other,
        )
    }
}
