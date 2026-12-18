package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdsDocument
import io.github.amichne.kast.protocol.contract.ExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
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
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy

/** The CALLERS query of `proof.target` or another named declaration, its budget, and the shared set resources. */
internal object NativeDeclaredEffectQuery {
    fun resourceBytes(name: String): ByteArray =
        checkNotNull(javaClass.classLoader.getResourceAsStream("declared-effect-sets/$name")).use { it.readBytes() }

    fun named(id: String) =
        QueryDeclaredEffectSetsDocument.Named(
            DeclaredEffectSetIdsDocument.parse(listOf(DeclaredEffectSetIdDocument.parse(id).traceRefined()))
                .traceRefined()
        )

    /** The default output shows each caller with its relation facts; occurrences also carry IMPACT seeds. */
    val symbols: QueryOutputDocument =
        QueryOutputDocument.Symbols(
            effectSetBounded(
                listOf(
                    QuerySymbolFieldDocument.NAME,
                    QuerySymbolFieldDocument.LOCATION,
                    QuerySymbolFieldDocument.SIGNATURE,
                )
            )
        )

    fun request(
        sets: QueryDeclaredEffectSetsDocument? = null,
        output: QueryOutputDocument = symbols,
        destination: QueryDirectoryScopeDocument = directory(),
        name: String = "target",
        kind: QueryDeclarationKindDocument = QueryDeclarationKindDocument.FUNCTION,
    ) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.Name(
                        effectSetText(name),
                        SymbolDiscoveryMatchDocument.EXACT_NAME,
                        QueryLocalDeclarationsDocument.EXCLUDE,
                    ),
                    QueryScopeDocument(effectSetBounded(listOf(effectSetText("main"))), directory(), null),
                    effectSetBounded(listOf(kind)),
                ),
            steps =
                effectSetBounded(listOf(QueryStepDocument.Related(RelationKindDocument.CALLERS, domain(destination)))),
            output = output,
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
            executionBudget =
                ExecutionBudgetDocument(
                    maxElapsedMillis = NativeScopedTraceFixture.resources.elapsedTimeLimit,
                    maxWorkUnits = NativeScopedTraceFixture.resources.workUnitLimit,
                    maxResults = NativeScopedTraceFixture.resources.resultLimit,
                    maxReturnedBytes = ReturnedByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
                ),
            declaredEffects = sets,
        )

    fun directory(path: String = NativeScopedTraceFixture.SOURCE_DIRECTORY) =
        QueryDirectoryScopeDocument(effectSetText(path), QueryContainmentDocument.DESCENDANTS)

    private fun domain(directory: QueryDirectoryScopeDocument) =
        QueryExpansionScopeDocument.Sources(
            sourceSets = effectSetBounded(listOf(effectSetText("main"))),
            directory = directory,
            sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
            generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        )

    val budget =
        QueryBudget(
            NativeScopedTraceFixture.resources,
            QueryByteLimit.parse(NativeScopedTraceFixture.RETURNED_BYTES).traceRefined(),
        )
    val policy =
        QueryInvocationPolicy(
            previewRows = NativeScopedTraceFixture.resources.resultLimit,
            previewBytesLimit = budget.returnedBytes,
            retainedBytes = QueryByteLimit.parse(32_000_000L).traceRefined(),
            previewBytes = CanonicalQueryCliDocuments::previewBytes,
        )
}

private fun effectSetText(value: String) = ProtocolText.parse(value).traceRefined()

private fun <Value> effectSetBounded(values: List<Value>) = BoundedProtocolList.create(values).traceRefined()
