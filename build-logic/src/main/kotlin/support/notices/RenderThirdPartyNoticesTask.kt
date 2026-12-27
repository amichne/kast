package support.notices

import kotlinx.serialization.json.Json
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.ArtifactCollection
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.zip.ZipFile

/** A library jar from a repository. Gradle resolved its coordinates, so no file name is parsed. */
class ShippedLibrary(
    @get:Input val module: String,
    @get:Input val version: String,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val jar: File,
)

/** The libraries of a collection that comes from repositories, without the modules of this build. */
fun ArtifactCollection.shippedLibraries(): Provider<List<ShippedLibrary>> =
    resolvedArtifacts.map { artifacts -> artifacts.flatMap(::shippedLibrary).sortedBy { "${it.module}:${it.version}" } }

private fun shippedLibrary(artifact: ResolvedArtifactResult): List<ShippedLibrary> =
    listOf(artifact.id.componentIdentifier).filterIsInstance<ModuleComponentIdentifier>()
        .map { ShippedLibrary(it.moduleIdentifier.toString(), it.version, artifact.file) }

/** Writes the license terms of the libraries that a product ships, and rejects a library without declared terms. */
@CacheableTask
abstract class RenderThirdPartyNoticesTask : DefaultTask() {
    @get:Nested abstract val libraries: ListProperty<ShippedLibrary>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val declaration: RegularFileProperty

    /** Holds `licenses`, the full license texts, and `texts`, the notices of single components. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val textDirectory: DirectoryProperty

    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction
    fun render() {
        val declared = declaration.get().asFile
        val document = Json.decodeFromString(ThirdPartyNoticesDocument.serializer(), declared.readText())
        val texts = LicenseTexts(
            licenses = textsIn(textDirectory.get().dir("licenses").asFile),
            components = textsIn(textDirectory.get().dir("texts").asFile),
        )
        when (val result = renderNotices(document, libraries.get().map(::facts), texts)) {
            is NoticesResult.Rendered -> outputFile.get().asFile.writeText(result.text)
            is NoticesResult.Rejected -> throw GradleException(
                "THIRD_PARTY_NOTICES_REJECTED: correct ${declared.name}\n" +
                    result.problems.joinToString("\n", transform = ::describe),
            )
        }
    }

    private fun textsIn(directory: File): Map<String, String> =
        directory.listFiles().orEmpty().associate { it.name to it.readText() }

    private fun facts(library: ShippedLibrary): LibraryFacts =
        ZipFile(library.jar).use { jar ->
            val entries = jar.entries().asSequence().map { it.name }.toSet()
            LibraryFacts(LibraryModule(library.module), library.version, entries)
        }
}

private fun describe(problem: NoticeProblem): String = when (problem) {
    is NoticeProblem.Undeclared -> "UNDECLARED ${problem.module.value}: the product ships it; add its license terms"
    is NoticeProblem.NotShipped -> "NOT_SHIPPED ${problem.module.value}: the product does not ship it; remove it"
    is NoticeProblem.DeclaredTwice -> "DECLARED_TWICE ${problem.module.value}: keep one component for it"
    is NoticeProblem.MissingEntry -> "MISSING_ENTRY ${problem.module.value}: the jar has no ${problem.entry}"
    is NoticeProblem.MissingText -> "MISSING_TEXT ${problem.fileName}: no such file with license texts"
}
