package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.VirtualFile
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import kotlinx.coroutines.runBlocking

/** The compiler gives a source declaration one key in each checkout, and the key alone finds the declaration again. */
class NativeDeclarationKeyTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testOneKeySelectsTheSameDeclarationInTwoCheckouts() = runBlocking {
        val sdk = sdk()
        val first = checkout("first", sdk, SOURCES)
        val keys = first.rows(run(everything)).mapNotNull { it.key as? QuerySymbolKeyDocument.Available }
        assertEquals(EXPECTED_KEYS, keys.map(::text).toSet())
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
                checkNotNull(getOrCreateProjectBaseDir().findChild("first")).delete(this)
            }
        }
        val second = checkout("second", sdk, MOVED_SOURCES)
        for (key in EXPECTED_KEYS) {
            val row = second.rows(run(source(key))).single()
            assertEquals(key, text(checkNotNull(row.key)))
        }
    }

    fun testAnAbsentKeyNamesTheOverloadsThatExist() = runBlocking {
        val rejection = checkout("only", sdk(), SOURCES).rejection(source("v1:function:demo.total:(kotlin/Long)"))
        assertEquals(DeclarationKeyRejectionReason.NOT_FOUND, rejection.reason)
        assertEquals(
            setOf("v1:function:demo.total:(kotlin/Int)", "v1:function:demo.total:(kotlin/String)"),
            rejection.candidates.values.map { it.key.value }.toSet(),
        )
    }

    fun testAnAbsentConstructorNamesTheConstructorsThatExist() = runBlocking {
        val rejection = checkout("only", sdk(), SOURCES).rejection(source("v1:constructor:demo.Order:(kotlin/Long)"))
        assertEquals(DeclarationKeyRejectionReason.NOT_FOUND, rejection.reason)
        assertEquals(
            setOf("v1:constructor:demo.Order:(kotlin/String)", "v1:constructor:demo.Order:()"),
            rejection.candidates.values.map { it.key.value }.toSet(),
        )
    }

    fun testASharedKeyNeedsAScope() = runBlocking {
        val hidden = "package demo\nprivate fun hidden() = 1\n"
        val fixture = checkout("only", sdk(), mapOf("demo/a/A.kt" to hidden, "demo/b/B.kt" to hidden))
        val key = "v1:function:demo.hidden:()"
        val rejection = fixture.rejection(source(key))
        assertEquals(DeclarationKeyRejectionReason.AMBIGUOUS, rejection.reason)
        assertEquals(listOf(key, key), rejection.candidates.values.map { it.key.value })
        val files = rejection.candidates.values.map { it.file.value.substringAfterLast('/') }.toSet()
        assertEquals(setOf("A.kt", "B.kt"), files)
        assertEquals(1, fixture.rows(run(source(key, "src/demo/b"))).size)
    }

    fun testADeclarationWithoutAKeySaysSo() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        val local = fixture.rows(run(named("step", QueryLocalDeclarationsDocument.INCLUDE))).single()
        assertEquals(QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.LOCAL_DECLARATION), local.key)
        val compiled =
            QueryFromDocument.Library(packetQueryText("listOfNotNull"), packetQueryText("kotlin.collections"))
        val library = fixture.rows(run(compiled))
        assertEquals(
            setOf(QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.LIBRARY_DECLARATION)),
            library.map { it.key }.toSet(),
        )
    }

    private fun text(key: QuerySymbolKeyDocument): String = (key as QuerySymbolKeyDocument.Available).value.value

    private suspend fun NativeScopedTraceFixture.answer(request: QueryRunRequest.Run) =
        protocol()
            .execute(
                request = request,
                lease = lease,
                budget = NativePacketQueryServices.budget,
                policy = policy,
            )

    private suspend fun NativeScopedTraceFixture.rows(
        request: QueryRunRequest.Run
    ): List<QueryResultItemDocument.ExactSymbol> =
        when (val outcome = answer(request)) {
            is OperationOutcome.Complete ->
                outcome.evidence.payload.items.values.map { it as QueryResultItemDocument.ExactSymbol }
            is OperationOutcome.Qualified -> error("Partial answer: ${outcome.qualification}")
            is OperationOutcome.Rejected -> error("Rejected: ${outcome.reason}")
        }

    private suspend fun NativeScopedTraceFixture.rejection(
        source: QueryFromDocument
    ): QueryRunRejection.DeclarationKeyRejected {
        return (answer(run(source)) as OperationOutcome.Rejected).reason as QueryRunRejection.DeclarationKeyRejected
    }

    private fun sdk(): Sdk {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("declaration-key-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return sdk
    }

    /** Each checkout has its own root, lease, reference authority and retained state, as a restarted Host has. */
    private fun checkout(directory: String, sdk: Sdk, sources: Map<String, String>): NativeScopedTraceFixture {
        lateinit var base: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            base =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    getOrCreateProjectBaseDir().createChildDirectory(this, directory)
                }
        }
        return NativeSourceContextFixture(project = project, base = base, module = module, sdk = sdk)
            .prepare(sources)
            .first
    }
}

private val SOURCES =
    mapOf(
        "demo/Orders.kt" to
            """
            package demo
            class Order(val id: String) {
                constructor() : this("none")
                fun add(line: String) = Unit
            }
            enum class State { OPEN }
            typealias Id = String
            val String.width: Int get() = length
            fun total(count: Int): Int {
                fun step() = count
                return step()
            }
            fun total(text: String) = text.length
            fun <T> List<T>.pick(block: (T) -> Boolean): T = first(block)
            fun later(block: suspend (index: Int, Id?) -> Unit) = block
            """
                .trimIndent()
    )

/** The same declarations in another order, at other offsets and in other files of the package. */
private val MOVED_SOURCES =
    mapOf(
        "demo/moved/Totals.kt" to
            """
            package demo
            // The compiler identity of a declaration has no position.
            fun <T> List<T>.pick(block: (T) -> Boolean): T = first(block)
            fun later(block: suspend (index: Int, Id?) -> Unit) = block
            fun total(text: String) = text.length
            fun total(count: Int): Int = count
            typealias Id = String
            """
                .trimIndent(),
        "demo/Orders.kt" to
            """
            package demo
            val String.width: Int get() = length
            enum class State { CLOSED, OPEN }
            class Order(val id: String) {
                fun other() = Unit
                fun add(line: String) = Unit
                constructor() : this("none")
            }
            """
                .trimIndent(),
    )

private val EXPECTED_KEYS =
    setOf(
        "v1:class:demo.Order",
        "v1:constructor:demo.Order:(kotlin/String)",
        "v1:constructor:demo.Order:()",
        "v1:property:demo.Order.id",
        "v1:function:demo.Order.add:(kotlin/String)",
        "v1:class:demo.State",
        "v1:enum_entry:demo.State.OPEN",
        "v1:type_alias:demo.Id",
        "v1:property:demo.width:[kotlin/String]",
        "v1:function:demo.total:(kotlin/Int)",
        "v1:function:demo.total:(kotlin/String)",
        "v1:function:demo.later:(suspend(kotlin/Int,kotlin/String?)->kotlin/Unit)",
        "v1:function:demo.pick:<1>[kotlin/collections/List<T>]((T)->kotlin/Boolean)",
    )

private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
        retainedBytes = NativePacketQueryServices.budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )

private val everywhere = QueryScopeDocument(sourceSets = null, directory = null, packageName = null)

private val everything =
    QueryFromDocument.Symbols(
        QueryMatchDocument.All,
        everywhere,
        packetQueryList(QueryDeclarationKindDocument.entries),
    )

private fun named(name: String, locals: QueryLocalDeclarationsDocument) =
    QueryFromDocument.Symbols(
        QueryMatchDocument.Name(packetQueryText(name), SymbolDiscoveryMatchDocument.EXACT_NAME, locals),
        everywhere,
        packetQueryList(listOf(QueryDeclarationKindDocument.FUNCTION)),
    )

private fun source(key: String, directory: String? = null) =
    QueryFromDocument.DeclarationKey(
        DeclarationKeyDocument.parse(key).packetQueryRefined(),
        everywhere.copy(
            directory =
                directory?.let {
                    QueryDirectoryScopeDocument(packetQueryText(it), QueryContainmentDocument.DESCENDANTS)
                }
        ),
    )

private fun run(source: QueryFromDocument) =
    QueryRunRequest.Run(
        from = source,
        steps = packetQueryList(emptyList()),
        output = QueryOutputDocument.Symbols(packetQueryList(listOf(QuerySymbolFieldDocument.KEY))),
        execution =
            QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
    )
