package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory

class LibraryLoggingProcessTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `schema library diagnostics do not enter normal process output`() {
        val output = probe(SchemaLoggingProbe::class.java)
        val reply = output.stdout
        assertEquals(1, reply.count { it == '\n' })
        assertEquals(setOf("outcome"), Json.parseToJsonElement(reply).jsonObject.keys)
        assertEquals("READY", Json.parseToJsonElement(reply).jsonObject.getValue("outcome").jsonPrimitive.content)
        assertEquals("", output.stderr)
    }

    @Test
    fun `default logging needs no XML parser and sends only errors to stderr`() {
        val output = probe(LibraryLoggingProbe::class.java, "-Djavax.xml.parsers.SAXParserFactory=unavailable.Parser")
        assertEquals("", output.stdout)
        val pattern = Regex("""\d{2}:\d{2}:\d{2}\.\d{3} \[main] ERROR cold -- visible error""")
        assertTrue(pattern.matches(output.stderr.trimEnd()), output.stderr)
    }

    @Test
    fun `an explicit logback configuration retains precedence`() {
        val configuration = directory.resolve("custom.xml")
        Files.writeString(
            configuration,
            """
            <configuration>
              <appender name="probe" class="ch.qos.logback.core.ConsoleAppender">
                <target>System.err</target>
                <encoder><pattern>custom %msg%n</pattern></encoder>
              </appender>
              <root level="WARN"><appender-ref ref="probe" /></root>
            </configuration>
            """
                .trimIndent(),
        )
        val output = probe(LibraryLoggingProbe::class.java, "-Dlogback.configurationFile=$configuration")
        assertEquals("", output.stdout)
        assertEquals(listOf("custom hidden warning", "custom visible error"), output.stderr.trimEnd().lines())
    }

    private data class ProbeOutput(val stdout: String, val stderr: String)

    private fun probe(main: Class<*>, vararg options: String): ProbeOutput {
        val stdout = directory.resolve("stdout")
        val stderr = directory.resolve("stderr")
        val process =
            ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin/java").toString(),
                    *options,
                    "-cp",
                    System.getProperty("java.class.path"),
                    main.name,
                )
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile())
                .apply { environment().clear() }
                .start()
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue(), Files.readString(stderr))
            return ProbeOutput(Files.readString(stdout), Files.readString(stderr))
        } finally {
            if (process.isAlive) process.destroyForcibly().waitFor()
        }
    }
}

@Serializable private data class SchemaLoggingReady(val outcome: String)

object SchemaLoggingProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val schema = checkNotNull(javaClass.getResource("/unknown-hosted-keyword.schema.json")).readText()
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema).initializeValidators()
        println(Json.encodeToString(SchemaLoggingReady("READY")))
    }
}

object LibraryLoggingProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val logger = LoggerFactory.getLogger("cold")
        logger.warn("hidden warning")
        logger.error("visible error")
    }
}
