package conventions.closedflow

import conventions.syntax.KotlinScanRequest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlinx.serialization.json.Json

/** Standalone parser process. Its runtime contains the pinned compiler and no Kotlin Gradle plugin. */
object ClosedFlowMain {
    @JvmStatic
    fun main(arguments: Array<String>) {
        val request = Json.decodeFromString<KotlinScanRequest>(Files.readString(Path.of(arguments.single())))
        val root = Path.of(request.root)
        val sources = request.sources.map { ClosedFlowSource(it, Files.readString(root.resolve(it))) }
        val violations = ClosedFlowGuard().verify(sources, Files.readString(Path.of(request.baseline)))
        val summary = "Closed flow: ${sources.size} files, ${violations.size} violations."
        val report = Path.of(request.report)
        Files.createDirectories(report.parent)
        Files.write(report, violations.flatMap { it.render() } + summary)
        println(Files.readString(report))
        if (violations.isNotEmpty()) exitProcess(1)
    }
}
