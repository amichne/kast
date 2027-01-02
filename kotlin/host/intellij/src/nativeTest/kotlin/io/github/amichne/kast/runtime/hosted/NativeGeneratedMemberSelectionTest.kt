package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import kotlinx.coroutines.runBlocking

/**
 * An exact name that the compiler generates for a class in the selected file has no source declaration. Selection
 * rejects it as compiler-generated rather than answering that nothing of that name exists; a name that truly does not
 * exist, and a member the source declares itself, keep their ordinary answers.
 */
class NativeGeneratedMemberSelectionTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testDataClassComponentIsRejectedAsCompilerGenerated() = runBlocking {
        val fixture = prepare()
        assertEquals(Rows.Generated, fixture.rows(exact("component1", "src/model/GroupInfo.kt")))
        assertEquals(Rows.Generated, fixture.rows(exact("component2", "src/model/GroupInfo.kt")))
        assertEquals(Rows.Generated, fixture.rows(exact("copy", "src/model/GroupInfo.kt")))
    }

    fun testEnumValuesIsRejectedAsCompilerGenerated() = runBlocking {
        val fixture = prepare()
        assertEquals(Rows.Generated, fixture.rows(exact("valueOf", "src/model/Mode.kt")))
    }

    fun testNamesTheCompilerDoesNotGenerateStayAbsent() = runBlocking {
        val fixture = prepare()
        // GroupInfo has two properties, so no third component exists.
        assertEquals(Rows.Complete(emptySet()), fixture.rows(exact("component3", "src/model/GroupInfo.kt")))
        assertEquals(Rows.Complete(emptySet()), fixture.rows(exact("missingName", "src/model/GroupInfo.kt")))
        // A plain class gets no component functions.
        assertEquals(Rows.Complete(emptySet()), fixture.rows(exact("component1", "src/model/Plain.kt")))
        // Only the canonical spelling is generated.
        assertEquals(Rows.Complete(emptySet()), fixture.rows(exact("component01", "src/model/GroupInfo.kt")))
    }

    fun testAPackageRestrictionThatExcludesTheFileKeepsTheEmptyAnswer() = runBlocking {
        val fixture = prepare()
        assertEquals(
            Rows.Complete(emptySet()),
            fixture.rows(exact("component1", "src/model/GroupInfo.kt", packageName = "other")),
        )
        assertEquals(Rows.Generated, fixture.rows(exact("component1", "src/model/GroupInfo.kt", packageName = "model")))
    }

    fun testAMemberTheSourceDeclaresStaysSelectable() = runBlocking {
        val fixture = prepare()
        assertEquals(Rows.Complete(setOf("toString")), fixture.rows(exact("toString", "src/model/Labelled.kt")))
    }

    private sealed interface Rows {
        data class Complete(val names: Set<String>) : Rows

        data object Generated : Rows
    }

    private suspend fun NativeScopedTraceFixture.rows(request: QueryRunRequest.Run): Rows =
        when (
            val outcome =
                protocol()
                    .execute(
                        request = request,
                        lease = lease,
                        budget = NativePacketQueryServices.budget,
                        policy = policy,
                    )
        ) {
            is OperationOutcome.Complete ->
                Rows.Complete(
                    outcome.evidence.payload.items.values
                        .map { checkNotNull((it as QueryResultItemDocument.ExactSymbol).name).value }
                        .toSet()
                )
            is OperationOutcome.Rejected -> {
                assertEquals(
                    QueryRunRejection.ExecutionRejected(
                        QueryExecutionRejectionDocument.DISCOVERY_NAME_COMPILER_GENERATED
                    ),
                    outcome.reason,
                )
                Rows.Generated
            }
            is OperationOutcome.Qualified -> error("Selection returned $outcome")
        }

    private fun prepare(): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("generated-member-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return NativeSourceContextFixture(
                project = project,
                base = getOrCreateProjectBaseDir(),
                module = module,
                sdk = sdk,
            )
            .prepare(SOURCES)
            .first
    }
}

private val SOURCES =
    mapOf(
        "model/GroupInfo.kt" to
            """
            package model
            data class GroupInfo(val name: String, val size: Int)
            fun read(info: GroupInfo): Int {
                val (_, size) = info
                return size
            }
            """
                .trimIndent(),
        "model/Mode.kt" to
            """
            package model
            enum class Mode { ON, OFF }
            """
                .trimIndent(),
        "model/Plain.kt" to
            """
            package model
            class Plain(val name: String)
            """
                .trimIndent(),
        "model/Labelled.kt" to
            """
            package model
            data class Labelled(val label: String) {
                override fun toString(): String = label
            }
            """
                .trimIndent(),
    )

private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
        retainedBytes = NativePacketQueryServices.budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )

private fun exact(name: String, file: String, packageName: String? = null) =
    QueryRunRequest.Run(
        from =
            QueryFromDocument.Symbols(
                QueryMatchDocument.Name(
                    packetQueryText(name),
                    SymbolDiscoveryMatchDocument.EXACT_NAME,
                    QueryLocalDeclarationsDocument.EXCLUDE,
                ),
                QueryScopeDocument(
                    packetQueryList(listOf(packetQueryText("main"))),
                    QueryDirectoryScopeDocument(packetQueryText(file), QueryContainmentDocument.DESCENDANTS),
                    packageName?.let {
                        QueryPackageScopeDocument(packetQueryText(it), QueryContainmentDocument.DIRECT)
                    },
                ),
                packetQueryList(listOf(QueryDeclarationKindDocument.FUNCTION)),
            ),
        steps = packetQueryList(emptyList()),
        output = QueryOutputDocument.Symbols(packetQueryList(listOf(QuerySymbolFieldDocument.NAME))),
        execution =
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
    )
