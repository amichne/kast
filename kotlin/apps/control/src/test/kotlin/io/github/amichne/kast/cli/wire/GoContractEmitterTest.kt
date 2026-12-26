package io.github.amichne.kast.cli.wire

import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** The expected Go text is written by hand. The Go gate proves that the real contracts compile and match gofmt. */
class GoContractEmitterTest {
    @Test
    fun `a document that the JVM writes holds each value and can have a view of some fields`() {
        assertEquals(
            """
            type Report struct {
            	Schema int              `json:"schema"`
            	Limit  Milliseconds     `json:"limit"`
            	Exits  map[string]int64 `json:"exits"`
            	Lines  []ReportLine     `json:"lines"`
            }

            type ReportVersions struct {
            	Schema int `json:"schema"`
            }

            type Milliseconds int64

            type ReportLine struct {
            	Text string `json:"text"`
            }

            """
                .trimIndent(),
            body(GoContract.JvmWrites(Report.serializer().descriptor, listOf(GoView("Versions", setOf("schema"))))),
        )
    }

    @Test
    fun `a document that Go writes has a constructor that requires each field without a default`() {
        assertEquals(
            """
            type Entry struct {
            	Path  string  `json:"path"`
            	Link  string  `json:"link"`
            	Mode  int     `json:"mode"`
            	Owner *string `json:"owner,omitempty"`
            	Note  *string `json:"note,omitempty"`
            }

            type EntryPath string

            type EntryLink string

            // NewEntry takes each field that a reader requires.
            func NewEntry(
            	path EntryPath,
            	link EntryLink,
            	mode int,
            ) Entry {
            	return Entry{
            		Path: string(path),
            		Link: string(link),
            		Mode: mode,
            	}
            }

            """
                .trimIndent(),
            body(GoContract.GoWrites(Entry.serializer().descriptor, emptyList())),
        )
    }

    @Test
    fun `each contract that Go cannot hold stops the generator`() {
        rejects("OPEN_CONTRACT", Opaque.serializer().descriptor)
        rejects("OMITTED_FIELD", Entry.serializer().descriptor)
        val report = GoContract.JvmWrites(Report.serializer().descriptor, emptyList())
        rejects("GO_NAME_COLLISION", report, report)
        rejects("UNKNOWN_FIELD", report.copy(views = listOf(GoView("Versions", setOf("version")))))
    }

    private fun rejects(code: String, descriptor: SerialDescriptor) =
        rejects(code, GoContract.JvmWrites(descriptor, emptyList()))

    private fun rejects(code: String, vararg contracts: GoContract) {
        val failure =
            assertThrows<IllegalStateException> {
                val _ = emitGo(VERSION, contracts.toList())
            }
        assertTrue(failure.message.orEmpty().startsWith(code), failure.message)
    }

    private fun body(contract: GoContract): String = emitGo(VERSION, listOf(contract)).substringAfter("= 7\n)\n\n")

    private companion object {
        val VERSION = listOf(GoVersion("ReportSchemaVersion", 7))
    }
}

@JvmInline @Serializable private value class Milliseconds(val value: Long)

@Serializable private data class ReportLine(val text: String)

@Serializable
private data class Report(
    val schema: Int,
    val limit: Milliseconds,
    val exits: Map<String, Long>,
    val lines: List<ReportLine>,
)

@Serializable
private data class Entry(
    val path: String,
    val link: String,
    val mode: Int,
    val owner: String? = null,
    val note: String = "none",
)

@Serializable private data class Opaque(val body: JsonElement)
