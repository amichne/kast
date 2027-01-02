package io.github.amichne.kast.relation.intellij

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.JarFileSystem
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.idea.facet.getOrCreateConfiguredFacet
import org.jetbrains.kotlin.psi.KtClass

/**
 * The serialization plugin gives a `@Serializable` class a companion with no source. In `Box.serializer()`, K2 resolves
 * `Box` to that companion, and the name is a use of the class. In `Box.Companion.serializer()`, `Companion` names the
 * companion and not the class.
 */
class NativeGeneratedCompanionReferenceTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "generated-companion-reference-jdk"

    override fun runInDispatchThread() = false

    fun testClassNameThatStandsForAGeneratedCompanionIsAUseOfTheClass() {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            configureSerialization()
            fixture =
                prepareReferenceFixture(TARGET_SOURCE, CALLER_SOURCE) { file ->
                    file.declarations.filterIsInstance<KtClass>().single()
                }
        }
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue(
            "References through a generated companion must be complete, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        assertEquals(
            listOf(
                CALLER_SOURCE.indexOf("Box.serializer]") to RelationReferenceContext.COMPANION,
                CALLER_SOURCE.indexOf("Box.serializer()") to RelationReferenceContext.COMPANION,
                CALLER_SOURCE.indexOf("Box.Companion") to RelationReferenceContext.CODE,
            ),
            (compilation as RelationCompilation.Complete)
                .batch
                .referenceOccurrences
                .map { it.occurrence.range.startInclusive to it.context }
                .sortedBy { it.first },
        )
    }

    private fun configureSerialization() {
        val core = PathManager.getJarPathForClass(Class.forName("kotlinx.serialization.KSerializer"))
        checkNotNull(core) { "The serialization runtime is not on the test class path" }
        val root = checkNotNull(JarFileSystem.getInstance().refreshAndFindFileByPath("$core!/"))
        ModuleRootModificationUtil.addModuleLibrary(module, root.url)
        // The Kotlin plugin carries the compiler's serialization plugin. The IDE loads it for a module that names it.
        val kotlinPlugin = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.kotlin")))
        val plugin = kotlinPlugin.pluginPath.resolve("kotlinc/lib/kotlinx-serialization-compiler-plugin.jar")
        check(plugin.toFile().isFile) { "The serialization compiler plugin is missing at $plugin" }
        val models = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
        try {
            module.getOrCreateConfiguredFacet(
                modelsProvider = models,
                useProjectSettings = false,
                commitModel = true,
            ) {
                configuration.settings.compilerArguments =
                    K2JVMCompilerArguments().apply { pluginClasspaths = arrayOf(plugin.toString()) }
            }
        } finally {
            models.dispose()
        }
    }
}

private const val TARGET_SOURCE =
    "package proof\nimport kotlinx.serialization.Serializable\n@Serializable\nclass Box(val weight: Int)\n"

private const val CALLER_SOURCE =
    "package consumer\n/** See [proof.Box.serializer]. */\nfun caller() = proof.Box.serializer()\nfun named() = proof.Box.Companion.serializer()\n"
