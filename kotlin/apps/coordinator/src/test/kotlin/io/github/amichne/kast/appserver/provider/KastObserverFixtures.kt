package io.github.amichne.kast.appserver.provider

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.CompilerReceiverDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.CompilerSymbolEvidenceDocument
import io.github.amichne.kast.protocol.contract.CompilerTypeParameterCountDocument
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryExpandedFrontierDocument
import io.github.amichne.kast.protocol.contract.QueryKnownMinimum
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.QueryWalkCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryWalkObservationDocument
import io.github.amichne.kast.protocol.contract.RelationFactCoverageDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationProvenanceDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.contract.SymbolQualifiedIdentityDocument
import io.github.amichne.kast.protocol.contract.TraversalDepthDocument
import io.github.amichne.kast.protocol.contract.TraversalLimitationDocument
import io.github.amichne.kast.protocol.contract.TraversalProgressDocument
import io.github.amichne.kast.protocol.contract.TraversalRecordDocument
import io.github.amichne.kast.protocol.contract.TraversalStrategyDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object KastObserverFixtures {
    val changePlan =
        """
        {
          "status": "completed",
          "document": {
            "operation": "change.plan",
            "status": "complete",
            "planIdentity": "plan:opaque",
            "changes": [{
              "path": "cli/src/main/kotlin/sample/EventConsumer.kt",
              "kind": "update",
              "diff": "@@ class EventConsumer @@\n-    fun consume() = old()\n+    fun consume() = new()"
            }]
          }
        }
        """
            .trimIndent()

    val changeApply =
        """
        {
          "status": "completed",
          "document": {
            "operation": "change.apply",
            "status": "complete",
            "receiptIdentity": "receipt:opaque",
            "changes": [{
              "path": "cli/src/main/kotlin/sample/EventConsumer.kt",
              "kind": "update",
              "diff": "@@ class EventConsumer @@\n-    fun consume() = old()\n+    fun consume() = new()"
            }]
          }
        }
        """
            .trimIndent()

    val changeRecover =
        """
        {
          "status": "completed",
          "document": {
            "operation": "change.recover",
            "status": "complete",
            "state": "rolled-back"
          }
        }
        """
            .trimIndent()

    val diagnosticCheck =
        """
        {
          "status": "completed",
          "document": {
            "operation": "diagnostic.check",
            "status": "complete",
            "diagnostics": [{
              "severity": "warning",
              "code": "UNUSED_PARAMETER",
              "message": "Parameter event is never used",
              "location": {
                "candidateSelector": "candidate:v2:hidden",
                "file": "events/core/src/main/kotlin/sample/EventConsumer.kt",
                "range": {"startInclusive": 72, "endExclusive": 77}
              }
            }]
          }
        }
        """
            .trimIndent()

    val sourceRead =
        """
        {
          "status": "completed",
          "document": {
            "operation": "source.read",
            "status": "complete",
            "snapshot": {
              "canonicalRoot": "/workspace",
              "generation": 42,
              "sourceState": "sha256:hidden",
              "file": "events/core/src/main/kotlin/sample/EventConsumer.kt",
              "textIdentity": "sha256:hidden",
              "coordinateUnit": "utf16-code-unit",
              "length": 154
            },
            "region": {
              "kind": "declaration",
              "selection": {
                "selector": "source-selector-v1:opaque",
                "range": {"startInclusive": 17, "endExclusive": 154}
              }
            },
            "entities": [],
            "text": {
              "type": "returned",
              "selection": {
                "selector": "source-selector-v1:opaque",
                "range": {"startInclusive": 17, "endExclusive": 154}
              },
              "text": "class EventConsumer(\n    private val source: EventSource,\n) {\n    fun consume(event: Event) = source.publish(event)\n}"
            }
          }
        }
        """
            .trimIndent()

    val queryOccurrences = queryOccurrenceOutcome(RelationKindDocument.CALLERS, qualified = false)
    val qualifiedQueryOccurrences = queryOccurrenceOutcome(RelationKindDocument.CALLERS, qualified = true)
    val mixedQueryOccurrences = queryOccurrenceOutcome(RelationKindDocument.CALLEES, qualified = false)
    val emptyQuery = queryOutcome(emptyList(), qualified = false)
    val queryWalk = queryWalkOutcome(qualified = false)
    val qualifiedQueryWalk = queryWalkOutcome(qualified = true)

    private fun queryOccurrenceOutcome(firstMeaning: RelationKindDocument, qualified: Boolean): String {
        val items: List<QueryResultItemDocument> =
            queryOccurrenceRelations(firstMeaning).map { fact ->
                QueryResultItemDocument.Occurrence(QueryReferenceDocument.ExactSymbol(fact.source.selector), fact)
            }
        return queryOutcome(items, qualified)
    }

    private fun queryWalkOutcome(qualified: Boolean): String {
        val (first, second) = queryWalkRelations()
        val consumer = first.target
        val checkout = first.source
        val audit = second.source
        val items: List<QueryResultItemDocument> =
            listOf(
                QueryResultItemDocument.TraversalRecord(
                    QueryReferenceDocument.ExactSymbol(checkout.selector),
                    TraversalRecordDocument(TraversalDepthDocument.parse(1).required(), first),
                ),
                QueryResultItemDocument.TraversalRecord(
                    QueryReferenceDocument.ExactSymbol(audit.selector),
                    TraversalRecordDocument(TraversalDepthDocument.parse(2).required(), second),
                ),
            )
        return queryOutcome(
            items = items,
            qualified = qualified,
            walkObservations = listOf(queryWalkObservation(consumer, qualified)),
            limitation = QueryLimitationDocument.TRAVERSAL_INCOMPLETE,
        )
    }

    private fun queryWalkRelations(): List<RelationFactDocument> {
        val consumer =
            symbol(
                name = "EventConsumer",
                signature = CompilerSignatureDocument.ClassLike(text("sample.events.EventConsumer")),
                file = "events/core/src/main/kotlin/sample/EventConsumer.kt",
                selector = "exact:v2:event-consumer",
                range = range(12, 140),
            )
        val checkout =
            symbol(
                name = "CheckoutService",
                signature = CompilerSignatureDocument.ClassLike(text("sample.checkout.CheckoutService")),
                file = "checkout/core/src/main/kotlin/sample/CheckoutService.kt",
                selector = "exact:v2:checkout-service",
                range = range(20, 180),
            )
        val audit =
            symbol(
                name = "recordEvent",
                signature = functionSignature(text("sample.audit.AuditSink.recordEvent")),
                file = "audit/src/main/kotlin/sample/AuditSink.kt",
                selector = "exact:v2:audit-sink",
                range = range(30, 96),
            )
        val first =
            relation(
                meaning = RelationKindDocument.CALLERS,
                source = checkout,
                target = consumer,
                candidate = "candidate:v2:checkout-call",
                range = range(88, 101),
            )
        val second =
            relation(
                meaning = RelationKindDocument.CALLERS,
                source = audit,
                target = checkout,
                candidate = "candidate:v2:audit-call",
                range = range(62, 75),
            )
        return listOf(first, second)
    }

    private fun queryWalkObservation(subject: SymbolDocument, qualified: Boolean): QueryWalkObservationDocument {
        val coverage =
            if (qualified)
                QueryWalkCoverageDocument.terminalIncomplete(
                        listOf(TraversalLimitationDocument.DEPTH_LIMIT_REACHED),
                        emptyList(),
                    )
                    .required()
            else QueryWalkCoverageDocument.Complete
        return QueryWalkObservationDocument(
            subject = QueryReferenceDocument.ExactSymbol(subject.selector),
            relation = RelationKindDocument.CALLERS,
            extent =
                io.github.amichne.kast.protocol.contract.TraversalExtentDocument.ThroughDepth(
                    ProtocolCount.parse(2).required()
                ),
            expandedFrontier = QueryExpandedFrontierDocument.parse(2).required(),
            progress =
                TraversalProgressDocument(
                    checkpointSequence = 1,
                    totalReads = 2,
                    totalEdges = 2,
                    maximumDepthReached = 2,
                ),
            strategy = TraversalStrategyDocument.BreadthFirst,
            partialExpansions = bounded(emptyList()),
            coverage = coverage,
            requestedDomain = io.github.amichne.kast.protocol.contract.QueryRelationRequestedDomainDocument.WORKSPACE,
            effectiveDomain = fixtureWalkDomain(),
            domainFingerprint =
                io.github.amichne.kast.protocol.contract.QueryRelationDomainFingerprint.parse("1".repeat(64))
                    .required(),
        )
    }

    private fun queryOutcome(
        items: List<QueryResultItemDocument>,
        qualified: Boolean,
        walkObservations: List<QueryWalkObservationDocument> = emptyList(),
        limitation: QueryLimitationDocument = QueryLimitationDocument.RELATION_INCOMPLETE,
    ): String {
        val result =
            QueryRunResult(
                question = fixtureQueryQuestion(),
                items = bounded(items),
                failures = bounded(emptyList()),
                omissions = bounded(emptyList()),
                walkObservations = bounded(walkObservations),
            )
        val envelope =
            EvidenceEnvelope(CanonicalOperation.QUERY_RUN.id, readTestGeneration(17).required(), result)
        val outcome: OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> =
            if (qualified) {
                OperationOutcome.Qualified(
                    envelope,
                    QueryRunQualification.create(
                            QueryKnownMinimum.parse(2).required(),
                            listOf(limitation),
                            QueryQualifiedProgressDocument.TerminalIncomplete(
                                QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE
                            ),
                        )
                        .required(),
                )
            } else OperationOutcome.Complete(envelope)
        val encoded =
            when (val projected = CanonicalQueryCliDocuments.project(outcome)) {
                is ProjectedOperationOutcome.Complete -> projected.document
                is ProjectedOperationOutcome.Qualified -> projected.document
                is ProjectedOperationOutcome.Rejected -> error("Successful observer fixture projected as rejected")
            }
        // The provider envelope defines its canonical operation document as an opaque payload.
        return invocationJson.encodeToString(KastCompletedDocument(Json.parseToJsonElement(encoded.value)))
    }

    private fun queryOccurrenceRelations(firstMeaning: RelationKindDocument): List<RelationFactDocument> {
        val checkout =
            symbol(
                name = "CheckoutService",
                signature = CompilerSignatureDocument.ClassLike(text("sample.checkout.CheckoutService")),
                file = "checkout/core/src/main/kotlin/sample/CheckoutService.kt",
                selector = "exact:v2:checkout-service",
                range = range(20, 180),
            )
        val audit =
            symbol(
                name = "recordEvent",
                signature = functionSignature(text("sample.audit.AuditSink.recordEvent")),
                file = "audit/src/main/kotlin/sample/AuditSink.kt",
                selector = "exact:v2:audit-sink",
                range = range(30, 96),
            )
        val consumer =
            symbol(
                name = "EventConsumer",
                signature = CompilerSignatureDocument.ClassLike(text("sample.events.EventConsumer")),
                file = "events/core/src/main/kotlin/sample/EventConsumer.kt",
                selector = "exact:v2:event-consumer",
                range = range(12, 140),
            )
        val first =
            relation(
                meaning = firstMeaning,
                source = checkout,
                target = consumer,
                candidate = "candidate:v2:checkout-call",
                range = range(88, 101),
            )
        val second =
            relation(
                meaning = RelationKindDocument.CALLERS,
                source = audit,
                target = consumer,
                candidate = "candidate:v2:audit-call",
                range = range(62, 75),
            )
        return listOf(first, second)
    }

    private fun symbol(
        name: String,
        signature: CompilerSignatureDocument,
        file: String,
        selector: String,
        range: SourceRangeDocument,
    ): SymbolDocument {
        val qualified =
            when (signature) {
                is CompilerSignatureDocument.Function -> signature.qualifiedIdentity
                is CompilerSignatureDocument.ClassLike -> signature.qualifiedIdentity
                else -> error("Unsupported observer fixture signature: $signature")
            }
        val kind =
            when (signature) {
                is CompilerSignatureDocument.Function -> SymbolKindDocument.FUNCTION
                is CompilerSignatureDocument.ClassLike -> SymbolKindDocument.CLASSLIKE
                else -> error("Unsupported observer fixture signature: $signature")
            }
        return SymbolDocument.create(
                selector = text(selector),
                kind = kind,
                name = text(name),
                qualifiedIdentity = SymbolQualifiedIdentityDocument.Available(qualified),
                file = text(file),
                range = range,
                compilerEvidence = CompilerSymbolEvidenceDocument.fromSignature(signature).required(),
            )
            .required()
    }

    private fun functionSignature(identity: ProtocolText) =
        CompilerSignatureDocument.Function(
            qualifiedIdentity = identity,
            receiver = CompilerReceiverDocument.Absent,
            contextReceivers = bounded(emptyList()),
            valueParameters = bounded(emptyList()),
            typeParameterCount = CompilerTypeParameterCountDocument.parse(0).required(),
        )

    private fun relation(
        meaning: RelationKindDocument,
        source: SymbolDocument,
        target: SymbolDocument,
        candidate: String,
        range: SourceRangeDocument,
    ) =
        RelationFactDocument(
            meaning = meaning,
            source = source,
            target = target,
            occurrence = RelationOccurrenceDocument(text(candidate), source.file, range),
            provenance = RelationProvenanceDocument.K2_AUTHORED_SOURCE,
            coverage = RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED,
            attribution = io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument.Lexical,
        )

    private fun range(start: Int, end: Int): SourceRangeDocument =
        SourceRangeDocument.create(ProtocolOffset.parse(start).required(), ProtocolOffset.parse(end).required())
            .required()

    private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).required()

    private fun <Value> bounded(values: List<Value>): BoundedProtocolList<Value> =
        BoundedProtocolList.create(values).required()

    private fun <Value, Failure> Refinement<Value, Failure>.required(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid typed observer fixture: $failure")
        }
}

private fun fixtureQueryQuestion(): io.github.amichne.kast.protocol.contract.QueryQuestionDocument {
    fun <Value, Failure> fixtureValue(value: io.github.amichne.kast.kernel.Refinement<Value, Failure>): Value =
        when (value) {
            is io.github.amichne.kast.kernel.Refinement.Refined -> value.value
            is io.github.amichne.kast.kernel.Refinement.Rejected -> error("Invalid question fixture: ${value.failure}")
        }
    return io.github.amichne.kast.protocol.contract.QueryQuestionDocument(
        io.github.amichne.kast.protocol.contract.QueryFromDocument.Location(
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolText.parse("Fixture.kt")),
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolOffset.parse(0)),
        ),
        fixtureValue(io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(emptyList())),
        io.github.amichne.kast.protocol.contract.QueryOutputDocument.Symbols(
            fixtureValue(
                io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(
                    listOf(io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument.NAME)
                )
            )
        ),
    )
}

private fun fixtureWalkDomain(): io.github.amichne.kast.protocol.contract.QueryRelationDomainDocument =
    io.github.amichne.kast.protocol.contract.QueryRelationDomainDocument(
        scope = io.github.amichne.kast.protocol.contract.QuerySemanticScopeDocument.Workspace,
        sourcePolicy = io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
        generatedSources = io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        libraries = io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        sourceSets = io.github.amichne.kast.protocol.contract.QueryDiscoverySourceSetsDocument.All,
        directory = null,
        packageName = null,
        declarationKinds =
            (io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(
                    emptyList<io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument>()
                ) as io.github.amichne.kast.kernel.Refinement.Refined)
                .value,
    )
