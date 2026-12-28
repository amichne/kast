package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.CompilerReceiverDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.CompilerSymbolEvidenceDocument
import io.github.amichne.kast.protocol.contract.CompilerTypeParameterCountDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedDeclaredEffectSetDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleUseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphBoundaryDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphSubjectDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExactLocationDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationFactCoverageDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationProvenanceDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.contract.SymbolDocument
import io.github.amichne.kast.protocol.contract.SymbolIdDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.contract.SymbolQualifiedIdentityDocument
import io.github.amichne.kast.protocol.contract.TraversalDepthDocument
import io.github.amichne.kast.protocol.contract.TraversalRecordDocument
import io.github.amichne.kast.protocol.contract.WeakestCallbackEvidenceDocument

internal fun <T> Refinement<T, *>.fixtureValue(): T =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Invalid recipe fixture: $failure")
    }

internal fun <T> bounded(vararg values: T) = BoundedProtocolList.create(values.toList()).fixtureValue()

internal fun text(value: String) = ProtocolText.parse(value).fixtureValue()

internal fun offset(value: Int) = ProtocolOffset.parse(value).fixtureValue()

internal fun symbols(vararg fields: QuerySymbolFieldDocument) = QueryOutputDocument.Symbols(bounded(*fields))

private fun range(start: Int, end: Int) = SourceRangeDocument.create(offset(start), offset(end)).fixtureValue()

private fun signature(identity: String, vararg parameters: String) =
    CompilerSignatureDocument.Function(
        qualifiedIdentity = text(identity),
        receiver = CompilerReceiverDocument.Absent,
        contextReceivers = bounded(),
        valueParameters = BoundedProtocolList.create(parameters.map(::text)).fixtureValue(),
        typeParameterCount = CompilerTypeParameterCountDocument.parse(0).fixtureValue(),
    )

private fun symbolId(key: String) = SymbolIdDocument.parse("sym:" + key.padEnd(43, 'A')).fixtureValue()

/** Fixed compiler facts for the recipe's caller pages. Selectors are opaque fixture identities. */
internal object RecipeCallers {
    private val steps = rule(set = "acme-steps", version = 1, digit = "c", id = "steps.step")
    private val flow = rule(set = "acme-flow", version = 2, digit = "d", id = "flow.once")
    private val file = text("Steps.kt")
    private val target = function("T", "demo.target", range(125, 146))
    private val run = function("run", "demo.Steps.run", range(0, 98))
    private val direct = function("direct", "demo.direct", range(98, 125))
    private val lexical = RelationCallerAttributionDocument.Lexical
    private val invoker = RelationCallerAttributionDocument.CallbackInvoker(steps)
    private val related = QueryStepDocument.Related(RelationKindDocument.CALLERS)
    private val selected =
        QueryProofModelDocument.declaredEffects(
            listOf(
                QueryAppliedDeclaredEffectSetDocument(
                    id = steps.set,
                    version = steps.version,
                    sha256 = steps.sha256,
                    rules = bounded(),
                )
            )
        )
    val question =
        QueryQuestionDocument(
            from = QueryFromDocument.References(bounded(QueryReferenceDocument.ExactSymbol(target.selector))),
            steps = bounded(related),
            output = symbols(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION),
            proofModel = selected.applying(steps.use("demo.Steps.step(()->kotlin/Unit)")),
        )
    val emptyEffectSet = question.copy(proofModel = selected)
    val chain = question.copy(steps = bounded(related, related))
    val occurrences = question.copy(output = QueryOutputDocument.Occurrences)
    val proofs = occurrences.copy(proofModel = selected.applying(flow.use("demo.Flow.once(()->kotlin/Unit)")))
    val named = question.copy(output = symbols(QuerySymbolFieldDocument.NAME))
    val walk = named.copy(steps = bounded(QueryStepDocument.Walk(RelationKindDocument.CALLERS)))

    val directRow = row(direct, edge(100, lexical, direct))
    val runRow = row(run, edge(30, invoker), edge(90, lexical))
    val invokerRow = row(run, edge(30, invoker))
    val caller = row(run, edge(42, invoker))
    val occurrenceRows = listOf(occurrence(20, lexical), occurrence(70, invoker))
    val proofRows =
        listOf(
            inPlace(
                0,
                CallbackInPlaceProofDocument.DeclaredEffect(flow),
                CallbackEvidenceClassDocument.DECLARED_RULE,
            ),
            inPlace(10, CallbackInPlaceProofDocument.CompilerScan, CallbackEvidenceClassDocument.SCANNED_BODY),
            inPlace(
                20,
                CallbackInPlaceProofDocument.BinaryContract,
                CallbackEvidenceClassDocument.ASSERTED_CONTRACT,
            ),
            occurrence(
                30,
                RelationCallerAttributionDocument.CallbackDeferred(
                    CallbackEvidenceClassDocument.REVIEWED_STANDARD_LIBRARY_CONTRACT
                ),
            ),
        )
    val traversalRows = occurrenceRows.map { occurrence ->
        QueryResultItemDocument.TraversalRecord(
            occurrence.ref,
            TraversalRecordDocument(TraversalDepthDocument.parse(1).fixtureValue(), occurrence.relation),
        )
    }

    fun outer(overloaded: Boolean): QueryResultItemDocument.ExactSymbol {
        val source =
            if (overloaded) function("outer", "demo.Steps.run", range(85, 120), "kotlin/Int")
            else function("outer", "outer", range(85, 120))
        return row(
            source,
            edge(30, invoker),
            edge(start = 90, proof = lexical, source = source, destination = run),
        )
    }

    fun fields(name: String) = row(function(name, "demo.$name", range(0, 20)))

    fun rejection(reference: QueryResultReference): QueryRunRejection.CompletionUnproven {
        val failure =
            QueryCallbackGraphFailureDocument(
                cause = QueryCallbackGraphCauseDocument.IncompleteScan,
                origin = QueryCallbackObservationOrigin.RELATION,
                group = offset(0),
                observation = offset(0),
                subject =
                    QueryCallbackGraphSubjectDocument.Callback(
                        QueryCallbackGraphBoundaryDocument.from(file, range(30, 36)),
                        QueryCallbackGraphBoundaryDocument.from(file, range(24, 40)),
                    ),
            )
        return QueryRunRejection.CompletionUnproven(
            model = selected.id,
            cause = QueryCompletionCauseDocument.CallbackGraphUnproven(failure),
            originalCoverage = QueryCompletionCoverageDocument.Complete,
            stop = QueryInvocationStop.COMPLETED,
            evidence =
                QueryCompletionEvidenceDocument.Retained(
                    reference,
                    bounded(directRow),
                    io.github.amichne.kast.protocol.contract.ProtocolOffset.parse(1)
                        .let { it as io.github.amichne.kast.kernel.Refinement.Refined }
                        .value,
                    emptyEffectSet,
                ),
        )
    }

    private fun QueryProofModelDocument.applying(use: QueryCallbackEffectRuleUseDocument) =
        withCallbackEvidence(
            QueryCallbackEvidenceDocument(
                WeakestCallbackEvidenceDocument.Weakest(CallbackEvidenceClassDocument.DECLARED_RULE),
                listOf(use),
            )
        )

    private fun QueryCallbackEffectRuleReferenceDocument.use(declaration: String) =
        QueryCallbackEffectRuleUseDocument(
            this,
            QueryAppliedCallbackEffectRuleDocument(
                rule,
                text(declaration),
                QueryAppliedCallbackEffectOriginDocument.Workspace,
            ),
        )

    private fun rule(set: String, version: Int, digit: String, id: String) =
        QueryCallbackEffectRuleReferenceDocument(
            set = DeclaredEffectSetIdDocument.parse(set).fixtureValue(),
            version = DeclaredEffectSetVersionDocument.parse(version).fixtureValue(),
            sha256 = DeclaredEffectSetDigest.parse(digit.repeat(64)).fixtureValue(),
            rule = CallbackEffectRuleIdDocument.parse(id).fixtureValue(),
        )

    private fun function(key: String, identity: String, span: SourceRangeDocument, vararg parameters: String) =
        SymbolDocument.create(
                selector = text("exact:v5:$key"),
                kind = SymbolKindDocument.FUNCTION,
                name = text(identity.substringAfterLast('.')),
                qualifiedIdentity = SymbolQualifiedIdentityDocument.Available(text(identity)),
                file = file,
                range = span,
                compilerEvidence =
                    CompilerSymbolEvidenceDocument.fromSignature(signature(identity, *parameters)).fixtureValue(),
            )
            .fixtureValue()

    private fun row(source: SymbolDocument, vararg edges: RelationFactDocument) =
        QueryResultItemDocument.ExactSymbol(
            ref = QueryReferenceDocument.ExactSymbol(source.selector),
            kind = source.kind,
            name = source.name,
            location = QueryExactLocationDocument(file, source.range),
            signature = null,
            connections = bounded(*edges),
            symbolId = symbolId(source.selector.value.substringAfterLast(':')),
        )

    private fun occurrence(start: Int, proof: RelationCallerAttributionDocument) =
        QueryResultItemDocument.Occurrence(QueryReferenceDocument.ExactSymbol(run.selector), edge(start, proof))

    private fun inPlace(start: Int, proof: CallbackInPlaceProofDocument, evidence: CallbackEvidenceClassDocument) =
        occurrence(start, RelationCallerAttributionDocument.CallbackInPlace(proof, evidence))

    private fun edge(
        start: Int,
        proof: RelationCallerAttributionDocument,
        source: SymbolDocument = run,
        destination: SymbolDocument = target,
    ) =
        RelationFactDocument(
            meaning = RelationKindDocument.CALLERS,
            source = source,
            target = destination,
            occurrence = RelationOccurrenceDocument(text("candidate:v5:$start"), file, range(start, start + 6)),
            provenance = RelationProvenanceDocument.K2_AUTHORED_SOURCE,
            coverage = RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED,
            attribution = proof,
        )
}

/** Offsets in the Widget.java source independently checked by the recipe's find test. */
internal object RecipeWidget {
    private val file = text("Widget.java")

    private fun within(path: ProtocolText) =
        QueryScopeDocument(
            directory = QueryDirectoryScopeDocument(path, QueryContainmentDocument.DESCENDANTS),
            packageName = null,
        )

    val declarations =
        QueryQuestionDocument(
            QueryFromDocument.Symbols(
                QueryMatchDocument.Name(
                    text("Widget"),
                    SymbolDiscoveryMatchDocument.EXACT_NAME,
                    QueryLocalDeclarationsDocument.EXCLUDE,
                ),
                within(text(".")),
                BoundedProtocolList.create(QueryDeclarationKindDocument.entries).fixtureValue(),
            ),
            bounded(),
            symbols(
                QuerySymbolFieldDocument.NAME,
                QuerySymbolFieldDocument.SIGNATURE,
                QuerySymbolFieldDocument.LOCATION,
            ),
        )
    val constructors =
        declarations.copy(
            from =
                QueryFromDocument.Symbols(
                    QueryMatchDocument.All,
                    within(file),
                    bounded(QueryDeclarationKindDocument.CONSTRUCTOR),
                ),
            output = symbols(QuerySymbolFieldDocument.SIGNATURE, QuerySymbolFieldDocument.LOCATION),
        )
    val widget =
        QueryResultItemDocument.ExactSymbol(
            ref = QueryReferenceDocument.ExactSymbol(text("exact:v5:A")),
            kind = SymbolKindDocument.CLASSLIKE,
            name = text("Widget"),
            location = QueryExactLocationDocument(file, range(0, 129), offset(39)),
            signature = CompilerSignatureDocument.ClassLike(text("demo.Widget")),
            connections = bounded(),
            symbolId = symbolId("A"),
        )
    val constructorRows =
        listOf(
            constructorRow(start = 52, name = 59, end = 70, signature = signature("demo.Widget.<init>")),
            constructorRow(start = 75, name = 82, end = 98, signature = signature("demo.Widget.<init>", "kotlin/Int")),
            constructorRow(start = 159, name = 159, end = 170, signature = signature("demo.Outer.Widget.<init>")),
        )

    private fun constructorRow(start: Int, name: Int, end: Int, signature: CompilerSignatureDocument.Function) =
        QueryResultItemDocument.ExactSymbol(
            ref = QueryReferenceDocument.ExactSymbol(text("exact:v5:C$name")),
            kind = SymbolKindDocument.CONSTRUCTOR,
            name = null,
            location = QueryExactLocationDocument(file, range(start, end), offset(name)),
            signature = signature,
            connections = bounded(),
            symbolId = symbolId("C$name"),
        )
}
