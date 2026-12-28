package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.change.protocol.replacement.CanonicalCallReplacementProtocol
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallArgumentConditionDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementSiteDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.query.protocol.evidenceBasis

/** Plans one call replacement in the IDE Host, over sources that the test names and one generated file. */
abstract class NativeCallReplacementFixtureTest : NativeSmartModeFixtureTest() {
    abstract override fun getModuleType(): ModuleType<*>

    protected fun CallReplacementSiteDocument.place() = "${file.value.substringAfter("/replacement/src/")}:$line"

    internal suspend fun NativeScopedTraceFixture.plan(request: CallReplacementPlanRequest): CallReplacementPlanResult =
        when (val outcome = execute(request)) {
            is OperationOutcome.Complete -> outcome.evidence.payload
            is OperationOutcome.Qualified -> error("Partial plan: ${outcome.qualification}")
            is OperationOutcome.Rejected -> error("Rejected: ${outcome.reason}")
        }

    internal suspend fun NativeScopedTraceFixture.rejection(request: CallReplacementPlanRequest) =
        when (val outcome = execute(request)) {
            is OperationOutcome.Complete -> error("Plan: ${outcome.evidence.payload.summary.value}")
            is OperationOutcome.Qualified -> error("Partial plan: ${outcome.qualification}")
            is OperationOutcome.Rejected -> outcome.reason
        }

    private suspend fun NativeScopedTraceFixture.execute(request: CallReplacementPlanRequest) =
        CanonicalCallReplacementProtocol(callReplacementReads(policy)).execute(request, lease, lease.evidenceBasis())

    internal fun fixture(sources: Map<String, String>): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        lateinit var base: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("replacement-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            base =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    getOrCreateProjectBaseDir().createChildDirectory(this, "replacement")
                }
        }
        val (fixture, files) =
            NativeSourceContextFixture(project = project, base = base, module = module, sdk = sdk)
                .prepare(
                    sources = sources + ("gen/Generated.kt" to GENERATED),
                    sourceSets = mapOf("" to "main", "gen" to "generated"),
                    generated = setOf("gen"),
                )
        check(files.isNotEmpty())
        return fixture
    }

    /** The roots that the Gradle import gives for `kotlin.srcDir(task)`: a source root in an excluded `build`. */
    internal fun importBuildOutput(output: String) {
        ApplicationManager.getApplication().invokeAndWait {
            val sources = checkNotNull(getOrCreateProjectBaseDir().findFileByRelativePath("replacement/src"))
            ModuleRootModificationUtil.updateModel(module) { native ->
                native.contentEntries.first().addExcludeFolder(checkNotNull(sources.findChild("build")))
                val root = checkNotNull(sources.findFileByRelativePath(output))
                native.addContentEntry(root).addSourceFolder(root, false)
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
    }
}

private val GENERATED =
    """
    package gen
    fun generated() = legacy.legacyFetch("g", null)
    """
        .trimIndent()

internal fun declarationKey(raw: String): DeclarationKeyDocument =
    DeclarationKeyDocument.parse(raw).packetQueryRefined()

internal fun nullLiteral(parameter: String) =
    packetQueryList(
        listOf<CallArgumentConditionDocument>(
            CallArgumentConditionDocument.ArgumentIsNullLiteral(packetQueryText(parameter))
        )
    )

private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
        retainedBytes = NativePacketQueryServices.budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )
