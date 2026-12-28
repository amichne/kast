package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.JarFileSystem
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypes
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolResolutionRequest
import io.github.amichne.kast.symbol.contract.render
import kotlinx.coroutines.runBlocking

/** Reads the facts of the declarations in a small module with the standard library and a JDK. */
sealed class DeclarationFactsNativeFixture : DeclarationSelectionNativeFixture() {
    protected fun prepare(vararg files: Pair<String, String>) {
        val stdlib = checkNotNull(PathManager.getJarPathForClass(Class.forName("kotlin.jvm.Throws")))
        ApplicationManager.getApplication().invokeAndWait {
            val root = checkNotNull(JarFileSystem.getInstance().refreshAndFindFileByPath("$stdlib!/"))
            ModuleRootModificationUtil.addModuleLibrary(module, root.url)
            val sdk = JavaSdk.getInstance().createJdk("declaration-facts-jdk", System.getProperty("java.home"), false)
            WriteAction.run<RuntimeException> { ProjectJdkTable.getInstance().addJdk(sdk, testRootDisposable) }
            ModuleRootModificationUtil.setModuleSdk(module, sdk)
        }
        prepareSources(files.associate { (name, text) -> name to text.trimIndent() })
    }

    protected fun facts(name: String, kind: CompilerSymbolKind = FUNCTION): DeclarationFacts =
        allFacts(name, kind).single()

    protected fun allFacts(name: String, kind: CompilerSymbolKind = FUNCTION): List<DeclarationFacts> {
        val request = request(setOf(kind), named(name), null)
        val model = model(request)
        val lease = request.scope.lease
        val outcome =
            ApplicationManager.getApplication().runReadAction<SymbolDiscoveryOutcome> {
                discover(setOf(kind), target = named(name))
            }
        val batch = (outcome as SymbolDiscoveryOutcome.Complete).batch
        return runBlocking {
            batch.candidates.indices
                .map { SymbolDiscoverySelection.select(batch, it).refined() }
                .map { selection ->
                    val resolved =
                        IntellijSymbolSelectorResolver()
                            .resolve(
                                project = project,
                                currentLease = lease,
                                request = SymbolResolutionRequest(selection),
                                modelCompilation = model,
                            )
                    (resolved as IntellijSymbolSelectorResolution.Resolved).selector
                }
                .sortedBy { it.range.startInclusive }
                .map { selector ->
                    reader()
                        .read(
                            project = project,
                            currentLease = lease,
                            request = ExactSymbolRequest(selector),
                            modelCompilation = model,
                        )
                        .refined()
                }
        }
    }

    internal fun reader() =
        IntellijDeclarationFactsReader(IntellijSearchScopeQueryAdapter(), IntellijCompilerPluginCoverage())

    protected fun DeclarationTypes.text(): String =
        when (this) {
            DeclarationTypes.NotCallable -> "none"
            is DeclarationTypes.Variable -> context.text() + receiver.text() + type.render()
            is DeclarationTypes.Function ->
                context.text() + receiver.text() + renderParameters() + ": " + result.render()
        }

    private fun List<DeclarationType>.text(): String =
        if (isEmpty()) "" else joinToString(", ", "context(", ") ") { it.render() }

    protected fun DeclarationFacts.parameterText() = (types as DeclarationTypes.Function).renderParameters()

    private fun DeclarationReceiver.text(): String =
        when (this) {
            DeclarationReceiver.Absent -> ""
            is DeclarationReceiver.Present -> "${type.render()}."
        }

    protected companion object {
        val CLASS = CompilerSymbolKind.CLASSLIKE
        val FUNCTION = CompilerSymbolKind.FUNCTION
        val PROPERTY = CompilerSymbolKind.PROPERTY
    }
}
