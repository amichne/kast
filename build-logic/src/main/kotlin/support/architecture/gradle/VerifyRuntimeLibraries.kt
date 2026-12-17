package support.architecture.gradle

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Project edges are checked by the architecture graph. This checks what external libraries
 * actually reach a production runtime, including file dependencies and transitive jars.
 * The IDE supplies its own classes. Even plugins must not redistribute those classes.
 */
@CacheableTask
abstract class VerifyRuntimeLibraries : DefaultTask() {
    @get:Input abstract val owner: Property<String>

    @get:Classpath abstract val libraries: ConfigurableFileCollection

    @get:OutputFile abstract val receipt: RegularFileProperty

    @TaskAction
    fun verify() {
        val projectId = owner.get()
        val checkSqlite = projectId !in sqliteRuntimes
        libraries.files.forEach { file ->
            val entry = try {
                when {
                    file.isDirectory -> file.walkTopDown().onFail { _, failure -> throw failure }
                        .filter(File::isFile)
                        .map { it.relativeTo(file).invariantSeparatorsPath }
                        .firstNotNullOfOrNull { forbidden(it, checkSqlite) }
                    file.isFile -> ZipFile(file).use { zip ->
                        zip.entries().asSequence().firstNotNullOfOrNull { forbidden(it.name, checkSqlite) }
                    }
                    else -> null
                }
            } catch (failure: IOException) {
                throw GradleException("Cannot inspect $projectId runtime library ${file.name}", failure)
            }
            if (entry != null) throw GradleException("$projectId runtime contains $entry in ${file.name}")
        }
        receipt.get().asFile.writeText("$projectId runtime libraries verified\n")
    }

    private fun forbidden(entry: String, checkSqlite: Boolean): String? {
        if (!entry.endsWith(".class")) return null
        val type = if (entry.startsWith("META-INF/versions/")) entry.replaceFirst(versionPrefix, "") else entry
        return when {
            type.startsWith("com/intellij/") -> "IntelliJ classes ($entry)"
            checkSqlite && type.startsWith("org/sqlite/") -> "SQLite classes ($entry)"
            else -> null
        }
    }

    private companion object {
        val versionPrefix = Regex("^META-INF/versions/[0-9]+/")
        val sqliteRuntimes = setOf(":evidence:sqlite", ":distribution:cli", ":cli", ":runtime:hosted")
    }
}
