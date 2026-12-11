package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.ExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.relation.contract.CallbackSummaryCachePreparationPort
import io.github.amichne.kast.runtime.hosted.packs.admitCallbackEffectPacks
import io.github.amichne.kast.runtime.hosted.packs.bind
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * A non-inline helper whose lambda the compiler cannot follow leaves CALLERS unproven; a workspace pack that declares
 * the effect closes it under `--packs`, and stronger compiler evidence refutes a wrong rule.
 */
class NativeCallbackEffectPackTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEveryHelperRejectsWithoutPacksAndCompletesWithItsRule(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_LIBRARY, "mocking.json")
        assertCallbackGraphUnproven(fixture, request())
        val complete = complete(fixture)
        // A non-inline lambda is not a named caller; its exact relationship is the callback observation.
        assertTrue(complete.items.values.isEmpty())
        val callback = complete.relationObservations.values.flatMap { it.callbackObservations.values }.single()
        assertEquals(
            "consumer.stubTarget",
            declaredIdentity(callback.lexicalOwner.compilerTarget.compilerEvidence.signature),
        )
        assertEquals("proof.target", declaredIdentity(callback.target.compilerTarget.compilerEvidence.signature))
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        assertEquals(QueryCallbackInvocationScanDocument.EXHAUSTIVE, flow.scan)
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals("mocking.Mocking.every", declaredIdentity(binding.target.compilerEvidence.signature))
        assertEquals("EXACTLY_ONCE", binding.invocationKind.name)
        val applied = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals("mocking.every", applied.rule.rule.value)
        val completion = complete.question.completion
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, completion.model)
        val pack = completion.packs.values.single()
        assertEquals("acme-mocking", pack.id.value)
        assertEquals(1, pack.version.value)
        assertEquals(CallbackEffectPackDigest.of(resourceBytes("mocking.json")), pack.sha256)
        val rule = pack.rules.values.single()
        assertEquals("mocking.every", rule.id.value)
        assertEquals("mocking.Mocking.every(()->T)", rule.declaration.value)
        assertEquals(QueryAppliedCallbackEffectOriginDocument.Workspace, rule.origin)
    }

    /**
     * Pack rules apply per query. Three runs share the Host's project fact store: a run without `--packs` after a pack
     * run answers exactly as the first, and the store was used, so a rule cannot have leaked into it.
     */
    fun testAPackRunLeavesTheNextRunWithoutPacksUnchanged(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_LIBRARY, "mocking.json")
        val summaries = fixture.hostedSummaries(MovingLiveReadAuthorityFixture(fixture.lease.workspaceRoot).admit())
        val unpacked = fixture.protocol(summaries = summaries)
        val before = assertCallbackGraphUnproven(fixture, request(), unpacked)
        val first = complete(fixture, summaries)
        val after = assertCallbackGraphUnproven(fixture, request(), unpacked)
        // Each run retains its own evidence under a fresh reference; every answer field is unchanged.
        assertEquals(before.model, after.model)
        assertEquals(before.cause, after.cause)
        assertEquals(
            (before.evidence as QueryCompletionEvidenceDocument.Retained).question,
            (after.evidence as QueryCompletionEvidenceDocument.Retained).question,
        )
        assertEquals(first.question, complete(fixture, summaries).question)
        val counters = fixture.observation.snapshot()
        println("PACK-ISOLATION counters=$counters")
    }

    fun testARuleTheBodyContradictsRejectsAndNamesTheRule(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_STORING, "mocking.json")
        val (protocol, admitted) = admit(fixture)
        val rejection = assertCallbackGraphUnproven(fixture, admitted, protocol)
        val evidence = rejection.evidence as QueryCompletionEvidenceDocument.Retained
        val read =
            protocol.execute(request = evidence.readRequest(), lease = fixture.lease, budget = budget, policy = policy)
        val result = (read as OperationOutcome.Qualified).evidence.payload
        val flow = result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
        val observed = flow as QueryCallbackFlowDocument.Observed
        assertTrue(
            "The contradiction must stay in the evidence: ${observed.obligations.values}",
            QueryCallbackFlowCauseDocument.PACK_RULE_CONTRADICTED in observed.obligations.values,
        )
        val binding = observed.binding as QueryCallbackBindingDocument.DependencyContract
        val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals("mocking.every", authority.rule.rule.value)
        assertEquals("acme-mocking", authority.rule.pack.value)
        // The pack applied, but its refuted rule supplied nothing, so the basis names the pack and no rule.
        val basis = result.question.completion
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, basis.model)
        assertEquals(
            listOf("acme-mocking" to emptyList<String>()),
            basis.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    fun testARuleNoDeclarationMatchesRejectsTheRunBeforeExecution(): Unit = runBlocking {
        val failure = bindingFailure(prepare(PackCase.EVERY_LIBRARY, "mocking-unresolved.json"))
        val unresolved = failure as QueryCallbackEffectPackFailureDocument.RuleUnresolved
        assertEquals("mocking.everything", unresolved.rule.rule.value)
        assertEquals("acme-mocking", unresolved.rule.pack.value)
    }

    fun testTwoDeclarationsMatchingOneRuleRejectAsAmbiguous(): Unit = runBlocking {
        val failure = bindingFailure(prepare(PackCase.EVERY_EXTENSIONS, "mocking-ambiguous.json"))
        assertEquals("mocking.every", (failure as QueryCallbackEffectPackFailureDocument.RuleAmbiguous).rule.rule.value)
    }

    fun testAParameterTheDeclarationLacksRejectsAsOutOfRange(): Unit = runBlocking {
        val failure = bindingFailure(prepare(PackCase.EVERY_LIBRARY, "mocking-out-of-range.json"))
        assertEquals(
            "mocking.every",
            (failure as QueryCallbackEffectPackFailureDocument.RuleParameterOutOfRange).rule.rule.value,
        )
    }

    /** An inline parameter is already followed by the compiler, so a rule on it neither applies nor is reported. */
    fun testARuleOnAnInlineParameterIsIgnored(): Unit = runBlocking {
        val fixture = prepare(PackCase.EVERY_INLINE, "mocking.json")
        val outcome =
            fixture.protocol().execute(request = request(), lease = fixture.lease, budget = budget, policy = policy)
        val unpacked = (outcome as OperationOutcome.Complete).evidence.payload
        val packed = complete(fixture)
        assertEquals(unpacked.items, packed.items)
        assertEquals(unpacked.relationObservations, packed.relationObservations)
        assertEquals(
            listOf("acme-mocking" to emptyList<String>()),
            packed.question.completion.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
        )
    }

    private suspend fun bindingFailure(fixture: NativeScopedTraceFixture): QueryCallbackEffectPackFailureDocument {
        val selected =
            (request(QueryCallbackEffectPacksDocument.All).admitCallbackEffectPacks(fixture.workspacePath())
                    as Refinement.Refined)
                .value
        val rejected = selected.bind(project)
        assertTrue("Expected a binding rejection, received $rejected", rejected is Refinement.Rejected)
        return ((rejected as Refinement.Rejected).failure as QueryRunRejection.CallbackEffectPackRejected).cause
    }

    private suspend fun complete(
        fixture: NativeScopedTraceFixture,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
    ): QueryRunResult {
        val (protocol, admitted) = admit(fixture, summaries)
        val outcome = protocol.execute(request = admitted, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer under the pack, received $outcome", outcome is OperationOutcome.Complete)
        return (outcome as OperationOutcome.Complete).evidence.payload
    }

    private suspend fun admit(
        fixture: NativeScopedTraceFixture,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
    ): Pair<CanonicalQueryProtocol, QueryRunRequest> {
        val selected =
            (request(QueryCallbackEffectPacksDocument.All).admitCallbackEffectPacks(fixture.workspacePath())
                    as Refinement.Refined)
                .value
        val admitted = (selected.bind(project) as Refinement.Refined).value
        return fixture.protocol(effects = admitted.effects, summaries = summaries) to admitted.request
    }

    private suspend fun assertCallbackGraphUnproven(
        fixture: NativeScopedTraceFixture,
        request: QueryRunRequest,
        protocol: CanonicalQueryProtocol = fixture.protocol(),
    ): QueryRunRejection.CompletionUnproven {
        val outcome = protocol.execute(request = request, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a typed rejection, received $outcome", outcome is OperationOutcome.Rejected)
        val reason = (outcome as OperationOutcome.Rejected).reason as QueryRunRejection.CompletionUnproven
        assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, reason.reason)
        return reason
    }

    private fun NativeScopedTraceFixture.workspacePath(): Path = Path.of(lease.workspaceRoot.value)

    private fun prepare(case: PackCase, pack: String): NativeScopedTraceFixture = prepare(case.files, pack, emptyList())

    private fun prepare(
        sources: List<Pair<String, String>>,
        pack: String,
        libraries: List<Path>,
    ): NativeScopedTraceFixture {
        lateinit var fixture: NativeScopedTraceFixture
        ApplicationManager.getApplication().invokeAndWait {
            val base = getOrCreateProjectBaseDir()
            val directory =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    base.createChildDirectory(this, "src").createChildDirectory(this, "backend-service-clients")
                }
            configureModule(base, directory, libraries)
            val files =
                WriteCommandAction.writeCommandAction(project).compute<List<VirtualFile>, RuntimeException> {
                    sources.map { (name, text) ->
                        directory.createChildData(this, name).also { it.setBinaryContent(text.toByteArray()) }
                    }
                }
            val packs = base.toNioPath().resolve("kast/packs").also(Files::createDirectories)
            Files.write(base.toNioPath().resolve(CALLBACK_EFFECT_MANIFEST_FILE), resourceBytes("kast-packs.json"))
            Files.write(packs.resolve("mocking.json"), resourceBytes(pack))
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val root = CanonicalWorkspaceRoot.fromCanonicalPath(base.toNioPath()).traceRefined()
            val model =
                WorkspaceSearchScopeModel.compile(
                    root,
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = module.name,
                            linkedBuildRoot = base.toNioPath(),
                            gradleProjectPath = ":effect-packs",
                            sourceSetName = "main",
                            sourceRoot = directory.toNioPath(),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                ) as WorkspaceSearchScopeModelCompilation.Compiled
            fixture = NativeScopedTraceFixture(project = project, root = root, model = model.model, files = files)
        }
        return fixture
    }

    private fun configureModule(base: VirtualFile, source: VirtualFile, libraries: List<Path>) {
        val sdk = JavaSdk.getInstance().createJdk("effect-pack-jdk", System.getProperty("java.home"), false)
        registerTestProjectJdk(sdk)
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.sdk = sdk
            model.addContentEntry(base).addSourceFolder(source, false)
            val roots = model.moduleLibraryTable.createLibrary("effect-pack-stdlib").modifiableModel
            val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
            roots.addRoot("jar://$stdlib!/", OrderRootType.CLASSES)
            libraries.forEach { roots.addRoot("jar://$it!/", OrderRootType.CLASSES) }
            roots.commit()
        }
    }

    private fun resourceBytes(name: String): ByteArray =
        checkNotNull(javaClass.classLoader.getResourceAsStream("callback-effect-packs/$name")).use { it.readBytes() }

    private fun request(packs: QueryCallbackEffectPacksDocument? = null) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.Name(
                        packText("target"),
                        SymbolDiscoveryMatchDocument.EXACT_NAME,
                        QueryLocalDeclarationsDocument.EXCLUDE,
                    ),
                    QueryScopeDocument(packBounded(listOf(packText("main"))), directory, null),
                    packBounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
                ),
            steps = packBounded(listOf(QueryStepDocument.Related(RelationKindDocument.CALLERS, domain))),
            output =
                QueryOutputDocument.Symbols(
                    packBounded(
                        listOf(
                            QuerySymbolFieldDocument.NAME,
                            QuerySymbolFieldDocument.LOCATION,
                            QuerySymbolFieldDocument.SIGNATURE,
                        )
                    )
                ),
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
            executionBudget =
                ExecutionBudgetDocument(
                    maxElapsedMillis = NativeScopedTraceFixture.resources.elapsedTimeLimit,
                    maxWorkUnits = NativeScopedTraceFixture.resources.workUnitLimit,
                    maxResults = NativeScopedTraceFixture.resources.resultLimit,
                    maxReturnedBytes = ReturnedByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
                ),
            packs = packs,
        )

    private val directory =
        QueryDirectoryScopeDocument(
            packText(NativeScopedTraceFixture.SOURCE_DIRECTORY),
            QueryContainmentDocument.DESCENDANTS,
        )
    private val domain =
        QueryExpansionScopeDocument.Sources(
            sourceSets = packBounded(listOf(packText("main"))),
            directory = directory,
            sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
            generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        )
    private val budget =
        QueryBudget(
            NativeScopedTraceFixture.resources,
            QueryByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
        )
    private val policy =
        QueryInvocationPolicy(
            previewRows = NativeScopedTraceFixture.resources.resultLimit,
            previewBytesLimit = budget.returnedBytes,
            retainedBytes = QueryByteLimit.parse(32_000_000L).traceRefined(),
            previewBytes = CanonicalQueryCliDocuments::previewBytes,
        )
}

private const val TARGETS =
    """
package proof

fun target(): Int = 1
"""

private enum class PackCase(val files: List<Pair<String, String>>) {
    /** `every` forwards its lambda to a library callable the compiler cannot see into. */
    EVERY_LIBRARY(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    fun <T> every(block: () -> T): Stubbing<T> = Stubbing(java.util.Optional.empty<T>().orElseGet(block))
}
""",
            "Caller.kt" to CALLER,
        )
    ),

    /** `every` stores its lambda in a field, which refutes an in-place rule. */
    EVERY_STORING(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    var recorded: Any? = null

    fun <T> every(block: () -> T): Stubbing<T>? {
        recorded = block
        return null
    }
}
""",
            "Caller.kt" to CALLER,
        )
    ),

    /** Two extensions share the rule's owner, name and parameters; only the receiver differs. */
    EVERY_EXTENSIONS(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

fun String.every(block: () -> Unit) {
    if (isNotEmpty()) java.util.Optional.empty<Unit>().orElseGet(block)
}

fun Int.every(block: () -> Unit) {
    if (this > 0) java.util.Optional.empty<Unit>().orElseGet(block)
}
""",
            "Caller.kt" to
                """
package consumer

import mocking.every

fun stubTarget() {
    "a".every { proof.target() }
}
""",
        )
    ),

    /** `every` is inline, so the compiler follows its lambda without any rule. */
    EVERY_INLINE(
        listOf(
            "Targets.kt" to TARGETS,
            "Mocking.kt" to
                """
package mocking

class Stubbing<T>(val value: T)

object Mocking {
    inline fun <T> every(block: () -> T): Stubbing<T> = Stubbing(block())
}
""",
            "Caller.kt" to CALLER,
        )
    ),
}

private const val CALLER =
    """
package consumer

import mocking.Mocking

fun stubTarget() {
    Mocking.every { proof.target() }
}
"""

private fun packText(value: String) = ProtocolText.parse(value).traceRefined()

private fun <Value> packBounded(values: List<Value>) = BoundedProtocolList.create(values).traceRefined()
