package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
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
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/** Real K2 discovery and references over independently named roots in the fixture's Gradle model. */
class NativeMultiplatformSourceScopeTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testOmittedSourceSetsDiscoverCommonDeclarationAndBothCallerRoots() = runBlocking {
        val fixture = prepare()
        val root = Path.of(fixture.lease.workspaceRoot.value)
        val protocol = fixture.protocol()
        val discovery = discoveryRequest()
        val discovered = protocol.execute(request = discovery, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected complete discovery, received $discovered", discovered is OperationOutcome.Complete)
        val declaration =
            (discovered as OperationOutcome.Complete).evidence.payload.items.values.single()
                as QueryResultItemDocument.ExactSymbol
        assertEquals(root.resolve("src/commonMain/Target.kt"), declaration.location?.file?.value?.let(root::resolve))

        val expansion = QueryStepDocument.Related(RelationKindDocument.REFERENCES, destinations)
        val references =
            discovery.copy(
                from = QueryFromDocument.References(packetQueryList(listOf(declaration.ref))),
                steps = packetQueryList(listOf(expansion)),
                output = QueryOutputDocument.Occurrences,
            )
        val sites = protocol.execute(request = references, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected complete references, received $sites", sites is OperationOutcome.Complete)
        val files =
            (sites as OperationOutcome.Complete).evidence.payload.items.values.map {
                root.resolve((it as QueryResultItemDocument.ReferenceOccurrence).occurrence.occurrence.file.value)
            }
        val expected = listOf("src/commonMain/CommonCaller.kt", "src/jvmMain/JvmCaller.kt").map(root::resolve)
        assertEquals(expected, files.sorted())
    }

    private fun prepare(): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("multiplatform-scope-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return NativeSourceContextFixture(
                project = project,
                base = getOrCreateProjectBaseDir(),
                module = module,
                sdk = sdk,
            )
            .prepare(
                sources =
                    mapOf(
                        "commonMain/Target.kt" to "package sample\nfun target() {}",
                        "commonMain/CommonCaller.kt" to "package sample\nfun commonCaller() { target() }",
                        "jvmMain/JvmCaller.kt" to "package sample\nfun jvmCaller() { target() }",
                    ),
                sourceSets = mapOf("commonMain" to "commonMain", "jvmMain" to "jvmMain"),
            )
            .first
    }

    private fun discoveryRequest() =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.Name(
                        text = packetQueryText("target"),
                        matching = SymbolDiscoveryMatchDocument.EXACT_NAME,
                        locals = QueryLocalDeclarationsDocument.EXCLUDE,
                    ),
                    QueryScopeDocument(
                        directory =
                            QueryDirectoryScopeDocument(
                                packetQueryText("src/commonMain"),
                                QueryContainmentDocument.DESCENDANTS,
                            ),
                        packageName = null,
                    ),
                    packetQueryList(listOf(QueryDeclarationKindDocument.FUNCTION)),
                ),
            steps = packetQueryList(emptyList()),
            output = QueryOutputDocument.Symbols(packetQueryList(listOf(QuerySymbolFieldDocument.LOCATION))),
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
        )

    private val destinations =
        QueryExpansionScopeDocument.Sources(
            directory = QueryDirectoryScopeDocument(packetQueryText("src"), QueryContainmentDocument.DESCENDANTS),
            sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
            generatedSources = QueryDiscoveryInclusionPolicyDocument.INCLUDE,
        )
    private val budget = NativePacketQueryServices.budget
    private val policy =
        QueryInvocationPolicy(
            previewRows = NativeScopedTraceFixture.resources.resultLimit,
            previewBytesLimit = budget.returnedBytes,
            retainedBytes = budget.returnedBytes,
            previewBytes = CanonicalQueryCliDocuments::previewBytes,
        )
}
