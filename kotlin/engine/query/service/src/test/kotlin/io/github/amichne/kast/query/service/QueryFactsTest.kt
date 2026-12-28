package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.QueryAlternatives
import io.github.amichne.kast.query.contract.QueryExactReferences
import io.github.amichne.kast.query.contract.QueryExecutionRejection
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryFactGap
import io.github.amichne.kast.query.contract.QueryFactPredicate
import io.github.amichne.kast.query.contract.QueryFactsFailure
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryOutputSyntax
import io.github.amichne.kast.query.contract.QueryPredicate
import io.github.amichne.kast.query.contract.QuerySourceSyntax
import io.github.amichne.kast.query.contract.QueryStepSyntax
import io.github.amichne.kast.query.contract.QuerySymbolFacts
import io.github.amichne.kast.query.contract.QuerySymbolField
import io.github.amichne.kast.query.contract.QuerySymbolFields
import io.github.amichne.kast.query.contract.QueryTypePosition
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.source.contract.SourceReadOperations
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationAnnotations
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesResult
import io.github.amichne.kast.symbol.contract.DeclarationClassPresence
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationFactsOperations
import io.github.amichne.kast.symbol.contract.DeclarationFactsResult
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationParameterListPattern
import io.github.amichne.kast.symbol.contract.DeclarationTypes
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDescriptionResult
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.contract.assumedUnimported
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class QueryFactsTest {
    private val fixture = QueryServiceTest()

    @Test
    fun `two predicates and the output read the facts of a row once`() = runTest {
        val reader = Facts(facts(), known(MARKER, DeclarationClassPresence.CLASS))

        val result = run(reader, setOf(QuerySymbolField.FACTS), QueryFactPredicate.Annotation(MARKER), openModality())

        val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, result)
        assertEquals(QuerySymbolFacts.Returned(facts()), complete.result.symbolRows().single().facts)
        assertEquals(1, reader.reads)
    }

    @Test
    fun `an output without the field returns no facts`() = runTest {
        val reader = Facts(facts())

        val result = run(reader, setOf(QuerySymbolField.NAME), openModality())

        val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, result)
        assertEquals(QuerySymbolFacts.Pending, complete.result.symbolRows().single().facts)
    }

    @Test
    fun `a declaration that differs gives a complete empty selection`() = runTest {
        val modifiers = QueryAlternatives.from(setOf(DeclarationModifier.SUSPEND)).refined()

        val result = run(Facts(facts()), emptySet(), QueryFactPredicate.Modifier(modifiers))

        val complete = assertInstanceOf(QueryExecutionResult.Complete::class.java, result)
        assertEquals(emptyList<Any>(), complete.result.symbolRows())
    }

    @Test
    fun `an unresolved annotation makes the selection not exhaustive and names the gap`() = runTest {
        val unresolved = facts(DeclarationAnnotationResolution.INCOMPLETE)
        val reader = Facts(unresolved, known(OTHER, DeclarationClassPresence.CLASS))

        val result = run(reader, emptySet(), QueryFactPredicate.Annotation(OTHER))

        val qualified = assertInstanceOf(QueryExecutionResult.Qualified::class.java, result)
        assertEquals(emptyList<Any>(), qualified.result.symbolRows())
        assertEquals(listOf(QueryLimitation.FACTS_INCOMPLETE), qualified.coverage.limitations)
        assertEquals(
            QueryFactsFailure.Unproven(QueryFactGap.ANNOTATION_UNRESOLVED),
            (qualified.result.failures.single() as QueryItemFailure.Facts).reason,
        )
    }

    @Test
    fun `a class name that selects nothing by mistake is rejected before a facts read`() = runTest {
        val type = QueryFactPredicate.TypeClass(QueryTypePosition.RETURN, OTHER)
        val annotation = QueryFactPredicate.Annotation(OTHER)
        val list = QueryFactPredicate.Parameters(DeclarationParameterListPattern.parse("(Strin)").refined())
        val otherName = known(OTHER, DeclarationClassPresence.OTHER_NAME)
        val absent = DeclarationClassNamesResult.Absent(assumedImported)
        val expected =
            mapOf(
                (annotation to absent) to QueryExecutionRejection.PREDICATE_CLASS_ABSENT,
                (type to absent) to QueryExecutionRejection.PREDICATE_CLASS_ABSENT,
                (type to otherName) to QueryExecutionRejection.PREDICATE_CLASS_NOT_CANONICAL,
                (annotation to otherName) to QueryExecutionRejection.PREDICATE_CLASS_NOT_CANONICAL,
                (list to absent) to QueryExecutionRejection.PREDICATE_CLASS_ABSENT,
            )
        for ((case, rejection) in expected) {
            val reader = Facts(facts(), case.second)
            assertEquals(QueryExecutionResult.Rejected(rejection), run(reader, emptySet(), case.first))
            assertEquals(0, reader.reads)
        }
    }

    @Test
    fun `a class name that an unimported root can hold names the roots`() = runTest {
        val roots = assumedUnimported("core/src/main/kotlin")
        val reader = Facts(facts(), DeclarationClassNamesResult.SourceRootsNotImported(roots))

        val result = run(reader, emptySet(), QueryFactPredicate.Annotation(OTHER))

        assertEquals(QueryExecutionResult.SourceRootsNotImported(roots), result)
    }

    @Test
    fun `a composition without a facts reader proves nothing`() = runTest {
        val unavailable = DeclarationFactsOperations.Unavailable

        assertEquals(
            QueryExecutionResult.Rejected(QueryExecutionRejection.PREDICATE_CLASS_UNPROVEN),
            run(unavailable, emptySet(), QueryFactPredicate.Annotation(MARKER)),
        )
        val output = assertInstanceOf(QueryExecutionResult.Qualified::class.java, run(unavailable, FACTS_FIELD))
        val reason = SymbolExactRejection.COMPILER_IDENTITY_UNAVAILABLE
        assertEquals(QuerySymbolFacts.Rejected(reason), output.result.symbolRows().single().facts)
        assertEquals(
            QueryFactsFailure.Rejected(reason),
            (output.result.failures.single() as QueryItemFailure.Facts).reason,
        )
    }

    private suspend fun run(
        reader: DeclarationFactsOperations,
        fields: Set<QuerySymbolField>,
        vararg predicates: QueryPredicate,
    ): QueryExecutionResult =
        with(fixture) {
            QueryService(
                    discovery = discoveryEmpty(qualified = false),
                    exact =
                        exactOperations(
                            describe = { SymbolDescriptionResult.Described(SymbolDescription.from(it)) },
                            resolve = { error("No discovery expected") },
                        ),
                    source = SourceReadOperations { error("Source read was not expected") },
                    relations = RelationOperations { error("Relation read was not expected") },
                    traversal = unexpectedQueryTraversal(),
                    traversalCeiling = queryTestTraversalCeiling(),
                    clock = QueryNanoClock(System::nanoTime),
                    facts = reader,
                )
                .run(request(plan(fields, predicates.toList()), 8L))
        }

    private fun plan(fields: Set<QuerySymbolField>, predicates: List<QueryPredicate>): AdmittedQueryPlan =
        with(fixture) {
            val selected = listOf(selector(selection()))
            admittedPlan(
                source = QuerySourceSyntax.ExactReferences(QueryExactReferences.from(selected).refined()),
                steps = predicates.map { QueryStepSyntax.Where(it) },
                output = QueryOutputSyntax.Symbols(QuerySymbolFields.from(fields).refined()),
            )
        }

    private fun known(name: DeclarationClassName, presence: DeclarationClassPresence) =
        DeclarationClassNamesResult.Classified(mapOf(name to presence))

    private fun openModality() =
        QueryFactPredicate.Modality(QueryAlternatives.from(setOf(DeclarationModality.OPEN)).refined())

    private fun facts(
        resolution: DeclarationAnnotationResolution = DeclarationAnnotationResolution.COMPLETE
    ): DeclarationFacts =
        DeclarationFacts(
            annotations = DeclarationAnnotations.of(setOf(MARKER), resolution),
            modifiers = emptySet(),
            modality = DeclarationModalityFact.Effective(DeclarationModality.OPEN),
            types = DeclarationTypes.NotCallable,
        )

    /** Immutable answers with a read count that lives inside one test. */
    private class Facts(
        private val value: DeclarationFacts,
        private val names: DeclarationClassNamesResult = DeclarationClassNamesResult.Classified(emptyMap()),
    ) : DeclarationFactsOperations {
        var reads = 0
            private set

        override suspend fun read(request: ExactSymbolRequest): DeclarationFactsResult {
            reads += 1
            return DeclarationFactsResult.Read(value)
        }

        override suspend fun classify(request: DeclarationClassNamesRequest): DeclarationClassNamesResult = names
    }

    private companion object {
        val MARKER = DeclarationClassName.parse("sample.Marker").refined()
        val OTHER = DeclarationClassName.parse("sample.Other").refined()
        val FACTS_FIELD = setOf(QuerySymbolField.FACTS)

        fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error("Expected a refined value, got $failure")
            }
    }
}
