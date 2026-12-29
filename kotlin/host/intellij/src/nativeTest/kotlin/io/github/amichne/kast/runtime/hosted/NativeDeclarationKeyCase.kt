package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.VirtualFile
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy

/** Reads declaration keys from the compiler in one checkout, and resolves them there. */
// JUnit must discover the concrete cases only, never this fixture as an empty test class.
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class NativeDeclarationKeyCase : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    protected fun text(key: QuerySymbolKeyDocument): String = (key as QuerySymbolKeyDocument.Available).value.value

    protected suspend fun NativeScopedTraceFixture.answer(request: QueryRunRequest.Run) =
        protocol()
            .execute(
                request = request,
                lease = lease,
                budget = NativePacketQueryServices.budget,
                policy = policy,
            )

    protected suspend fun NativeScopedTraceFixture.rows(
        request: QueryRunRequest.Run
    ): List<QueryResultItemDocument.ExactSymbol> =
        when (val outcome = answer(request)) {
            is OperationOutcome.Complete ->
                outcome.evidence.payload.items.values.map { it as QueryResultItemDocument.ExactSymbol }
            is OperationOutcome.Qualified -> error("Partial answer: ${outcome.qualification}")
            is OperationOutcome.Rejected -> error("Rejected: ${outcome.reason}")
        }

    protected suspend fun NativeScopedTraceFixture.rejection(
        source: QueryFromDocument
    ): QueryRunRejection.DeclarationKeyRejected {
        return (answer(run(source)) as OperationOutcome.Rejected).reason as QueryRunRejection.DeclarationKeyRejected
    }

    protected fun sdk(): Sdk {
        lateinit var sdk: Sdk
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("declaration-key-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
        }
        return sdk
    }

    /** Each checkout has its own root, lease, reference authority and retained state, as a restarted Host has. */
    protected fun checkout(directory: String, sdk: Sdk, sources: Map<String, String>): NativeScopedTraceFixture =
        sourceContext(directory, sdk).prepare(sources).first

    /** Removes a checkout, so that a later one holds the only declaration with each key. */
    protected fun removeCheckout(directory: String) =
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
                checkNotNull(getOrCreateProjectBaseDir().findChild(directory)).delete(this)
            }
        }

    /** One checkout with an authored root `src/main` and a generated root `src/gen`. */
    protected fun generatedCheckout(sources: Map<String, String>): NativeScopedTraceFixture =
        sourceContext("generated", sdk())
            .prepare(
                sources = sources,
                sourceSets = mapOf("main" to "main", "gen" to "main"),
                generated = setOf("gen"),
            )
            .first

    private fun sourceContext(directory: String, sdk: Sdk): NativeSourceContextFixture {
        lateinit var base: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            base =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    getOrCreateProjectBaseDir().createChildDirectory(this, directory)
                }
        }
        return NativeSourceContextFixture(project = project, base = base, module = module, sdk = sdk)
    }

    private val policy =
        QueryInvocationPolicy(
            previewRows = NativeScopedTraceFixture.resources.resultLimit,
            previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
            retainedBytes = NativePacketQueryServices.budget.returnedBytes,
            previewBytes = CanonicalQueryCliDocuments::previewBytes,
        )

    /** The scope of a public request that states none. */
    private val everywhere = QueryScopeDocument(sourceSets = null, directory = within("."), packageName = null)

    protected val everything =
        QueryFromDocument.Symbols(
            QueryMatchDocument.All,
            everywhere,
            packetQueryList(QueryDeclarationKindDocument.entries),
        )

    protected fun named(name: String, locals: QueryLocalDeclarationsDocument) =
        QueryFromDocument.Symbols(
            QueryMatchDocument.Name(packetQueryText(name), SymbolDiscoveryMatchDocument.EXACT_NAME, locals),
            everywhere,
            packetQueryList(QueryDeclarationKindDocument.entries - QueryDeclarationKindDocument.CONSTRUCTOR),
        )

    protected fun source(key: String, directory: String = ".") =
        QueryFromDocument.DeclarationKey(
            DeclarationKeyDocument.parse(key).packetQueryRefined(),
            everywhere.copy(directory = within(directory)),
        )

    private fun within(directory: String) =
        QueryDirectoryScopeDocument(packetQueryText(directory), QueryContainmentDocument.DESCENDANTS)

    protected fun run(source: QueryFromDocument, vararg steps: QueryStepDocument) =
        QueryRunRequest.Run(
            from = source,
            steps = packetQueryList(steps.toList()),
            output =
                QueryOutputDocument.Symbols(
                    packetQueryList(
                        listOf(
                            QuerySymbolFieldDocument.KEY,
                            QuerySymbolFieldDocument.LOCATION,
                            QuerySymbolFieldDocument.NAME,
                        )
                    )
                ),
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
        )

    protected fun related(kind: RelationKindDocument) =
        QueryStepDocument.Related(kind, QueryExpansionScopeDocument.Workspace)

    /** The file of each reference to each copy of the function, in a complete answer. */
    protected suspend fun NativeScopedTraceFixture.references(key: String): List<String> {
        val question =
            run(source(key), related(RelationKindDocument.REFERENCES)).copy(output = QueryOutputDocument.Occurrences)
        return when (val answer = answer(question)) {
            is OperationOutcome.Complete ->
                answer.evidence.payload.items.values
                    .map { checkNotNull(it as? QueryResultItemDocument.ReferenceOccurrence) }
                    .map { it.occurrence.occurrence.file.value }
                    .map { it.substringAfterLast('/') }
                    .sorted()
            is OperationOutcome.Qualified -> error("$key: ${answer.qualification}")
            is OperationOutcome.Rejected -> error("$key: ${answer.reason}")
        }
    }
}
