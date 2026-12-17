package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilation
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitation
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitationReason
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.intellij.IntellijDiagnosticCompilerAdapter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A module whose imported model names a JDK that the profile does not register has no JDK on its analysis classpath.
 * Its compiler output is an artifact of that broken model, so diagnostic check must qualify the file, never report it.
 */
class NativeDiagnosticModuleJdkTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testModuleWithRegisteredJdkReportsNoFindingsForJdkSupertypes() = runBlocking {
        val (lease, scope) = prepare()

        val result = IntellijDiagnosticCompilerAdapter().read(project, lease, scope)

        assertTrue(result.describe(), result is DiagnosticCompilation.Complete)
        assertEquals(emptyList<Any>(), (result as DiagnosticCompilation.Complete).batch.facts)
    }

    fun testModuleNamingAnUnregisteredJdkIsQualifiedInsteadOfReported() = runBlocking {
        val (lease, scope) = prepare()
        ApplicationManager.getApplication().invokeAndWait {
            ModuleRootModificationUtil.updateModel(module) { native ->
                native.setInvalidSdk(UNREGISTERED_JDK, JavaSdk.getInstance().name)
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }

        val result = IntellijDiagnosticCompilerAdapter().read(project, lease, scope)

        assertTrue(result.describe(), result is DiagnosticCompilation.Qualified)
        val qualified = result as DiagnosticCompilation.Qualified
        assertEquals(emptyList<Any>(), qualified.batch.facts)
        assertEquals(emptyList<Any>(), qualified.coverage.analyzedFiles)
        assertEquals(
            setOf(DiagnosticLimitation(scope.files.single(), DiagnosticLimitationReason.MODULE_JDK_UNREGISTERED)),
            qualified.coverage.limitations,
        )
    }

    private fun prepare(): Pair<SemanticReadLease, DiagnosticScope> {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("diagnostic-module-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        val base = getOrCreateProjectBaseDir()
        val source = NativeSourceContextFixture(project = project, base = base, module = module, sdk = sdk)
        val (fixture, files) = source.prepare(mapOf("Holder.kt" to HOLDER))
        val scope =
            when (val admitted = DiagnosticScope.fromCanonicalPaths(fixture.lease, files.map { it.toNioPath() })) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> error("scope rejected: ${admitted.failure}")
            }
        return fixture.lease to scope
    }
}

private const val UNREGISTERED_JDK = "corp-jdk-17"

private fun DiagnosticCompilation.describe(): String =
    when (this) {
        is DiagnosticCompilation.Complete -> "complete ${batch.facts.map { it.code.value }}"
        is DiagnosticCompilation.Qualified -> "qualified ${batch.facts.map { it.code.value }} ${coverage.limitations}"
        is DiagnosticCompilation.Rejected -> "rejected $reason"
    }

private const val HOLDER =
    """
package holder

import java.io.Serializable

sealed class Holder : Serializable {
    data class Some(val value: String) : Holder()

    fun failure(): Throwable = IllegalStateException("holder")
}
"""
