package io.github.amichne.kast.symbol.intellij

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationClassPresence
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.idea.facet.getOrCreateConfiguredFacet

/** Facts that the compiler gives for one declaration, including the result of the module's compiler plugins. */
class DeclarationFactsNativeTest : DeclarationFactsNativeFixture() {
    fun testOverrideInAnEnumEntryHasItsInferredReturnType() {
        prepare(
            "Backend.kt" to
                """
                package sample
                class Server
                enum class Backend : (Int) -> Any {
                    First {
                        override fun invoke(port: Int) = Server()
                    },
                    Second {
                        override fun invoke(port: Int) = Server()
                    }
                }
                """
        )
        assertEquals(
            listOf("(kotlin.Int): sample.Server", "(kotlin.Int): sample.Server"),
            allFacts("invoke").map { it.types.text() },
        )
    }

    fun testModifiersOfFunctionsClassesAndProperties() {
        prepare(
            "Shapes.kt" to
                """
                package sample
                suspend inline fun loaded(block: () -> Int) = block()
                data class Point(val x: Int)
                @JvmInline value class Name(val raw: String)
                sealed interface Root
                abstract class Base : Root {
                    open infix fun near(other: Int) = other
                    abstract operator fun plus(other: Int): Int
                }
                class Leaf : Base() {
                    override fun plus(other: Int) = other
                    val late: Int inline get() = 1
                    external fun native()
                }
                const val LIMIT = 1
                """
        )
        assertEquals(setOf(DeclarationModifier.SUSPEND, DeclarationModifier.INLINE), facts("loaded").modifiers)
        assertEquals(setOf(DeclarationModifier.DATA), facts("Point", CLASS).modifiers)
        assertEquals(setOf(DeclarationModifier.VALUE), facts("Name", CLASS).modifiers)
        assertEquals(setOf(DeclarationModifier.SEALED), facts("Root", CLASS).modifiers)
        assertEquals(setOf(DeclarationModifier.OPEN, DeclarationModifier.INFIX), facts("near").modifiers)
        assertEquals(
            listOf(
                setOf(DeclarationModifier.ABSTRACT, DeclarationModifier.OPERATOR),
                setOf(DeclarationModifier.OVERRIDE, DeclarationModifier.OPERATOR),
            ),
            allFacts("plus").map { it.modifiers },
        )
        assertEquals(setOf(DeclarationModifier.INLINE), facts("late", PROPERTY).modifiers)
        assertEquals(setOf(DeclarationModifier.EXTERNAL), facts("native").modifiers)
        assertEquals(setOf(DeclarationModifier.CONST), facts("LIMIT", PROPERTY).modifiers)
    }

    fun testAnnotationsOfEachUseSiteAndThroughAnAlias() {
        prepare(
            "Marks.kt" to
                """
                package sample
                annotation class Direct
                @Target(AnnotationTarget.FIELD) annotation class Stored
                typealias Renamed = Direct
                class Holder(@Direct val parameter: Int) {
                    @field:Stored var field = 1
                    @get:Direct val getter = 1
                }
                @Renamed fun aliased() = 1
                @Direct @Missing fun partial() = 1
                fun plain() = 1
                fun @receiver:Direct Int.received() = 1
                """
        )
        assertEquals(listOf("sample.Direct"), facts("parameter", PROPERTY).annotationNames())
        assertEquals(listOf("sample.Stored"), facts("field", PROPERTY).annotationNames())
        assertEquals(listOf("sample.Direct"), facts("getter", PROPERTY).annotationNames())
        assertEquals(listOf("sample.Direct"), facts("aliased").annotationNames())
        assertEquals(DeclarationAnnotationResolution.COMPLETE, facts("aliased").annotations.resolution)
        assertEquals(listOf("sample.Direct"), facts("partial").annotationNames())
        assertEquals(DeclarationAnnotationResolution.INCOMPLETE, facts("partial").annotations.resolution)
        assertEquals(emptyList<String>(), facts("plain").annotationNames())
        assertEquals(DeclarationAnnotationResolution.COMPLETE, facts("plain").annotations.resolution)
        assertEquals(emptyList<String>(), facts("received").annotationNames())
    }

    fun testJavaMembersHaveTheirOwnNamesAndPlatformTypes() {
        prepare(
            "Tool.java" to
                """
                package sample;
                import java.util.List;
                public class Tool {
                    @Deprecated public native List<String> run(String name, int... counts);
                    public final int size = 1;
                    @Missing public Missing partial() { return null; }
                }
                """,
            "Span.java" to "package sample;\npublic record Span(@Deprecated int start) {}\n",
            "Mode.java" to "package sample;\nenum Mode { LOW { @Deprecated int own(String... a) { return 1; } }; }\n",
        )
        val run = facts("run")
        val deprecated = listOf("java.lang.Deprecated", "kotlin.Deprecated")
        assertEquals(deprecated, run.annotationNames())
        assertEquals(setOf(DeclarationModifier.EXTERNAL), run.modifiers)
        assertEquals(DeclarationModalityFact.Effective(DeclarationModality.OPEN), run.modality)
        assertEquals(
            "(kotlin.String!, vararg kotlin.Int): kotlin.collections.List<kotlin.String!>!",
            run.types.text(),
        )
        assertEquals("(): <unresolved>", facts("partial").types.text())
        assertEquals(DeclarationAnnotationResolution.INCOMPLETE, facts("partial").annotations.resolution)
        assertEquals(emptyList<String>(), facts("partial").annotationNames())
        assertEquals("kotlin.Int", facts("size", PROPERTY).types.text())
        assertEquals("kotlin.Int", facts("start", PROPERTY).types.text())
        assertEquals(deprecated, facts("start", PROPERTY).annotationNames())
        assertEquals("(vararg kotlin.String!): kotlin.Int", facts("own").types.text())
        assertEquals(deprecated, facts("own").annotationNames())
    }

    fun testEffectiveModalityIsTheResultOfTheAllOpenPlugin() {
        prepare("Service.kt" to ALL_OPEN_SOURCE)
        assertEquals(DeclarationModality.FINAL, effective(facts("Service", CLASS)))
        assertEquals(DeclarationModality.FINAL, effective(facts("work")))

        configurePlugin(
            bundledPlugin("allopen-compiler-plugin.jar"),
            "org.jetbrains.kotlin.allopen:annotation=sample.Component",
        )

        for ((name, kind) in listOf("Service" to CLASS, "work" to FUNCTION, "state" to PROPERTY)) {
            val facts = facts(name, kind)
            assertEquals(name, DeclarationModality.OPEN, effective(facts))
            assertFalse("$name has no open keyword", DeclarationModifier.OPEN in facts.modifiers)
        }
        assertEquals(DeclarationModality.FINAL, effective(facts("sealedOff")))
        assertEquals(DeclarationModality.FINAL, effective(facts("Plain", CLASS)))
    }

    fun testAPluginThatTheIdeDropsLeavesModalityUnproven() {
        prepare("Service.kt" to ALL_OPEN_SOURCE)
        val library = archive("passive.jar", "sample/Library.class")
        val plugin =
            archive("other.jar", "META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar")

        configurePlugin(library)
        assertEquals(DeclarationModality.FINAL, effective(facts("Service", CLASS)))

        configurePlugin(plugin)
        assertEquals(DeclarationModalityFact.PluginNotApplied, facts("Service", CLASS).modality)
        assertEquals(listOf("sample.Component"), facts("Service", CLASS).annotationNames())
    }

    fun testANameIsAClassAnotherNameOrUnknown() {
        prepare("Marks.kt" to "package sample\nannotation class Direct { class Inner }\ntypealias Renamed = Direct\n")
        val expected =
            mapOf(
                "sample.Direct" to DeclarationClassPresence.CLASS,
                "sample.Direct.Inner" to DeclarationClassPresence.CLASS,
                "sample.Renamed" to DeclarationClassPresence.OTHER_NAME,
                "java.lang.Runnable" to DeclarationClassPresence.CLASS,
                "java.lang.String" to DeclarationClassPresence.OTHER_NAME,
                "kotlin.String" to DeclarationClassPresence.CLASS,
                "kotlin.IntArray" to DeclarationClassPresence.CLASS,
                "kotlin.Unit" to DeclarationClassPresence.CLASS,
                "kotlin.Nothing" to DeclarationClassPresence.CLASS,
                "kotlin.collections.MutableList" to DeclarationClassPresence.CLASS,
                "kotlin.collections.Map.Entry" to DeclarationClassPresence.CLASS,
                "kotlin.Throws" to DeclarationClassPresence.OTHER_NAME,
            )
        val lease = request(setOf(CLASS), named("Direct"), null).scope.lease
        val names = (expected.keys + "sample.Missing").map { DeclarationClassName.parse(it).refined() }.toSet()
        val classified = runBlocking { reader().classify(project, lease, DeclarationClassNamesRequest(lease, names)) }
        assertEquals(expected, classified.refined().mapKeys { it.key.value })
    }

    private fun bundledPlugin(name: String): Path {
        val kotlinPlugin = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.kotlin")))
        return kotlinPlugin.pluginPath.resolve("kotlinc/lib/$name").also { check(Files.isRegularFile(it)) { "$it" } }
    }

    private fun archive(name: String, entry: String): Path {
        val path = getOrCreateProjectBaseDir().toNioPath().resolve(name)
        ZipOutputStream(Files.newOutputStream(path)).use { archive ->
            archive.putNextEntry(ZipEntry(entry))
            archive.closeEntry()
        }
        return path
    }

    private fun configurePlugin(plugin: Path, vararg options: String) {
        ApplicationManager.getApplication().invokeAndWait {
            val models = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
            try {
                module.getOrCreateConfiguredFacet(
                    modelsProvider = models,
                    useProjectSettings = false,
                    commitModel = true,
                ) {
                    configuration.settings.compilerArguments =
                        K2JVMCompilerArguments().apply {
                            pluginClasspaths = arrayOf(plugin.toString())
                            pluginOptions = options.map { "plugin:$it" }.toTypedArray()
                        }
                }
            } finally {
                models.dispose()
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
    }

    private fun DeclarationFacts.annotationNames() = annotations.names.map { it.value }

    private fun effective(facts: DeclarationFacts): DeclarationModality =
        (facts.modality as DeclarationModalityFact.Effective).modality

    private companion object {
        const val ALL_OPEN_SOURCE =
            """
            package sample
            annotation class Component
            @Component class Service {
                fun work() = 1
                val state = 1
                final fun sealedOff() = 1
            }
            class Plain
            """
    }
}
