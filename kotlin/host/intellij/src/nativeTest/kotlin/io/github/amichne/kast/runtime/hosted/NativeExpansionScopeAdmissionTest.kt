package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceSummaryState
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument
import io.github.amichne.kast.protocol.contract.QueryRelationFailureDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/**
 * Real K2 discovery and references where one package spans two source roots. A destination package selects uses by each
 * file's package statement; a scope that selects no source is rejected with its own cause, never proven empty.
 */
class NativeExpansionScopeAdmissionTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testDestinationPackageSelectsUsesAcrossSourceRoots() = runBlocking {
        val case = prepare()
        assertEquals(
            setOf("src/main/sample/web/WebCaller.kt", "src/test/sample/web/WebCallerTest.kt"),
            case.referenceFiles(destinations(packageName = "sample.web")),
        )
        assertEquals(
            setOf(
                "src/main/sample/other/OtherCaller.kt",
                "src/main/sample/web/WebCaller.kt",
                "src/test/sample/web/WebCallerTest.kt",
            ),
            case.referenceFiles(destinations(packageName = "sample")),
        )
    }

    fun testVacuousDestinationScopesRejectWithTheirCause() = runBlocking {
        val case = prepare()
        // A directory that exists outside every source root, and one that does not exist: two causes.
        Files.createDirectories(case.root.resolve("sample.web"))
        assertEquals(
            listOf(QueryRelationFailureDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS),
            case.relationReasons(destinations(directory = "sample.web")),
        )
        assertEquals(
            listOf(QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT),
            case.relationReasons(destinations(directory = "src/main/sample/typo")),
        )
        assertEquals(
            listOf(QueryRelationFailureDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL),
            case.relationReasons(destinations(sourceSets = listOf("nonexistent"))),
        )
    }

    fun testVacuousDiscoveryDirectoryRejectsWithItsCause() = runBlocking {
        val fixture = fixture()
        Files.createDirectories(Path.of(fixture.lease.workspaceRoot.value).resolve("sample/api"))
        suspend fun rejection(directory: String) =
            fixture
                .protocol()
                .execute(request = discovery(directory), lease = fixture.lease, budget = budget, policy = policy)
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(
                    QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS
                )
            ),
            rejection("sample/api"),
        )
        // Inside a source root the path would be read, so only its absence can refuse it.
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_ABSENT)
            ),
            rejection("src/main/sample/typo"),
        )
    }

    private inner class Case(
        private val fixture: NativeScopedTraceFixture,
        private val target: QueryResultItemDocument.ExactSymbol,
    ) {
        val root: Path = Path.of(fixture.lease.workspaceRoot.value)

        suspend fun referenceFiles(scope: QueryExpansionScopeDocument): Set<String> {
            val outcome = references(scope)
            assertTrue("Expected complete references, received $outcome", outcome is OperationOutcome.Complete)
            return (outcome as OperationOutcome.Complete)
                .evidence
                .payload
                .items
                .values
                .map { item ->
                    val file = (item as QueryResultItemDocument.ReferenceOccurrence).occurrence.occurrence.file.value
                    root.relativize(root.resolve(file)).toString()
                }
                .toSet()
        }

        suspend fun relationReasons(scope: QueryExpansionScopeDocument): List<QueryRelationFailureDocument> {
            val outcome = references(scope)
            assertTrue("Expected a rejection, received $outcome", outcome is OperationOutcome.Rejected)
            val rejection = (outcome as OperationOutcome.Rejected).reason as QueryRunRejection.CompletionUnproven
            val evidence = rejection.evidence as QueryCompletionEvidenceDocument.Retained
            return (evidence.originalEvidenceSummary as QueryEvidenceSummaryState.Captured)
                .summary
                .relationReasons
                .values
        }

        private suspend fun references(scope: QueryExpansionScopeDocument) =
            fixture
                .protocol()
                .execute(
                    request =
                        discovery("src/main")
                            .copy(
                                from = QueryFromDocument.References(packetQueryList(listOf(target.ref))),
                                steps =
                                    packetQueryList(
                                        listOf(QueryStepDocument.Related(RelationKindDocument.REFERENCES, scope))
                                    ),
                                output = QueryOutputDocument.Occurrences,
                            ),
                    lease = fixture.lease,
                    budget = budget,
                    policy = policy,
                )
    }

    private suspend fun prepare(): Case {
        val fixture = fixture()
        val discovered =
            fixture
                .protocol()
                .execute(request = discovery("src/main"), lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected complete discovery, received $discovered", discovered is OperationOutcome.Complete)
        val target =
            (discovered as OperationOutcome.Complete).evidence.payload.items.values.single()
                as QueryResultItemDocument.ExactSymbol
        return Case(fixture, target)
    }

    private fun fixture(): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("expansion-scope-jdk", System.getProperty("java.home"), false)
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
                        "main/sample/api/Target.kt" to "package sample.api\nfun target() {}",
                        "main/sample/web/WebCaller.kt" to
                            "package sample.web\nimport sample.api.target\nfun webCaller() { target() }",
                        "main/sample/other/OtherCaller.kt" to
                            "package sample.other\nimport sample.api.target\nfun otherCaller() { target() }",
                        "test/sample/web/WebCallerTest.kt" to
                            "package sample.web\nimport sample.api.target\nfun webCallerTest() { target() }",
                    ),
                sourceSets = mapOf("main" to "main", "test" to "test"),
            )
            .first
    }

    private fun discovery(directory: String) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.Name(
                        packetQueryText("target"),
                        SymbolDiscoveryMatchDocument.EXACT_NAME,
                        QueryLocalDeclarationsDocument.EXCLUDE,
                    ),
                    QueryScopeDocument(
                        directory =
                            QueryDirectoryScopeDocument(
                                packetQueryText(directory),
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

    private fun destinations(
        directory: String? = null,
        packageName: String? = null,
        sourceSets: List<String>? = null,
    ) =
        QueryExpansionScopeDocument.Sources(
            sourceSets = sourceSets?.let { packetQueryList(it.map(::packetQueryText)) },
            directory =
                directory?.let {
                    QueryDirectoryScopeDocument(packetQueryText(it), QueryContainmentDocument.DESCENDANTS)
                },
            sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
            generatedSources = QueryDiscoveryInclusionPolicyDocument.INCLUDE,
            packageName =
                packageName?.let {
                    QueryPackageScopeDocument(packetQueryText(it), QueryContainmentDocument.DESCENDANTS)
                },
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
