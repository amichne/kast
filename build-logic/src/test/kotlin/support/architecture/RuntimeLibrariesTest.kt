package support.architecture

import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class RuntimeLibrariesTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `a transitive runtime IntelliJ leak fails even after the graph and clean library were cached`() {
        fixture()
        val library = directory.resolve("helper/support.jar")
        jar(library, "example/Tool")
        jar(directory.resolve("query/service/fixture.jar"), "com/intellij/psi/PsiFile")
        runner("consumeClasses").build()

        jar(library, "com/intellij/psi/PsiFile")
        val result = runner("consumeClasses").buildAndFail()
        assertTrue(result.output.contains(":query:service runtime contains IntelliJ classes"), result.output)
        assertTrue(result.output.contains("com/intellij/psi/PsiFile.class"), result.output)
        assertTrue(result.output.contains("Reusing configuration cache"), result.output)
    }

    @Test
    fun `SQLite remains with the store and its shipping runtimes and cannot enter a service`() {
        fixture()
        val library = directory.resolve("helper/support.jar")
        jar(library, "org/sqlite/JDBC", "META-INF/versions/17/")
        runner(":evidence:sqlite:verifyRuntimeLibraries").build()
        val result = runner("consumeClasses").buildAndFail()
        assertTrue(result.output.contains(":query:service runtime contains SQLite classes"), result.output)
        assertTrue(result.output.contains("META-INF/versions/17/org/sqlite/JDBC.class"), result.output)
    }

    @Test
    fun `a directory on the runtime path is inspected only for compiled verification`() {
        fixture()
        val type = "com/intellij/openapi/project/Project"
        val destination = directory.resolve("helper/expanded/$type.class")
        destination.parent.createDirectories()
        destination.writeBytes(bytecode(type))
        jar(directory.resolve("helper/support.jar"), "example/Tool")
        val graph = runner("generateVerificationGraph").build()
        assertTrue(graph.tasks.none { it.path.endsWith(":verifyRuntimeLibraries") })
        val result = runner("consumeClasses").buildAndFail()
        assertTrue(result.output.contains(":query:service runtime contains IntelliJ classes"), result.output)
        assertTrue(result.output.contains("$type.class"), result.output)
    }

    private fun fixture() {
        directory.resolve("settings.gradle").writeText(
            """
            rootProject.name = 'runtime-libraries-test'
            include ':kernel', ':query:service', ':evidence:sqlite'
            project(':kernel').projectDir = file('helper')
            gradle.lifecycle.beforeProject { group = 'example'; version = '1' }
            """.trimIndent(),
        )
        directory.resolve("build.gradle").writeText(
            """
            plugins { id 'kast.architecture' }
            configurations { checkedClasses { transitive = false } }
            dependencies {
                checkedClasses project(path: ':query:service', configuration: 'kastProductionClasses')
            }
            tasks.register('consumeClasses', Sync) {
                from configurations.checkedClasses
                into layout.buildDirectory.dir('verified')
            }
            """.trimIndent(),
        )
        module("helper", "runtimeOnly files('support.jar', 'expanded')")
        module(
            "query/service",
            """
            implementation project(':kernel')
            compileOnly files('fixture.jar')
            testRuntimeOnly files('fixture.jar')
            """.trimIndent(),
        )
        module("evidence/sqlite", "implementation project(':kernel')")
    }

    private fun module(name: String, dependencies: String) {
        val root = directory.resolve(name).createDirectories()
        root.resolve("build.gradle").writeText(
            "plugins { id 'java-library'; id 'kast.module-facts' }\ndependencies {\n$dependencies\n}\n",
        )
    }

    private fun jar(path: Path, type: String, prefix: String = "") {
        JarOutputStream(path.outputStream()).use { stream ->
            stream.putNextEntry(JarEntry("$prefix$type.class"))
            stream.write(bytecode(type))
            stream.closeEntry()
        }
    }

    private fun bytecode(type: String) = ClassWriter(0).apply {
        visit(Opcodes.V17, Opcodes.ACC_PUBLIC, type, null, "java/lang/Object", null)
        visitEnd()
    }.toByteArray()

    private fun runner(task: String): GradleRunner = GradleRunner.create()
        .withProjectDir(directory.toFile())
        .withPluginClasspath()
        .withArguments(task, "--isolated-projects", "--configuration-cache", "--console=plain", "--no-watch-fs", "--offline")
}
