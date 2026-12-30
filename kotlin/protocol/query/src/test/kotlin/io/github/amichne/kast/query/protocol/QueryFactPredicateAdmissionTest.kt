package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAbsentFactDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryModalityDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QueryTypePositionDocument
import io.github.amichne.kast.query.contract.QueryAbsentFact
import io.github.amichne.kast.query.contract.QueryAlternatives
import io.github.amichne.kast.query.contract.QueryFactPredicate
import io.github.amichne.kast.query.contract.QueryPredicate
import io.github.amichne.kast.query.contract.QueryStepSyntax
import io.github.amichne.kast.query.contract.QueryTypePosition
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationParameterListPattern
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class QueryFactPredicateAdmissionTest {
    @Test
    fun `each fact predicate admits its domain predicate`() {
        val name = DeclarationClassName.parse("sample.Marker").refined()
        val overload = "<T : kotlin.Number>(T, vararg kotlin.Int?)"
        val expected =
            mapOf(
                QueryPredicateDocument.Annotation(text("sample.Marker")) to QueryFactPredicate.Annotation(name),
                QueryPredicateDocument.DeclaredType(QueryTypePositionDocument.PARAMETER, text("sample.Marker")) to
                    QueryFactPredicate.TypeClass(QueryTypePosition.PARAMETER, name),
                QueryPredicateDocument.Modifier(list(QueryModifierDocument.SUSPEND)) to
                    QueryFactPredicate.Modifier(alternatives(DeclarationModifier.SUSPEND)),
                QueryPredicateDocument.Modality(list(QueryModalityDocument.OPEN)) to
                    QueryFactPredicate.Modality(alternatives(DeclarationModality.OPEN)),
                QueryPredicateDocument.Parameters(text(overload)) to
                    QueryFactPredicate.Parameters(DeclarationParameterListPattern.parse(overload).refined()),
            ) +
                QueryAbsentFactDocument.entries.zip(QueryAbsentFact.entries) { document, fact ->
                    QueryPredicateDocument.None(document) to QueryFactPredicate.Without(fact)
                }
        for ((document, predicate) in expected) {
            assertEquals(QueryStepSyntax.Where(predicate), QueryStepDocument.Where(document).syntax())
        }
    }

    @Test
    fun `a call filter admits the scope that must have no call`() {
        val document = QueryPredicateDocument.NotCalledIn(QueryExpansionScopeDocument.Workspace)

        assertEquals(
            QueryStepSyntax.Where(QueryPredicate.NotCalledIn(RelationSearchBoundary.WORKSPACE_SOURCES)),
            QueryStepDocument.Where(document).syntax(),
        )
    }

    @Test
    fun `text outside the grammar admits no predicate`() {
        val refused =
            listOf(
                QueryPredicateDocument.Annotation(text("sample..Marker")),
                QueryPredicateDocument.DeclaredType(QueryTypePositionDocument.RETURN, text("kotlin.Int?")),
                QueryPredicateDocument.Parameters(text("kotlin.String")),
                QueryPredicateDocument.Parameters(text("(kotlin.String")),
            )
        for (document in refused) assertNull(QueryStepDocument.Where(document).syntax(), document.toString())
    }

    private fun <Value : Enum<Value>> alternatives(value: Value) = QueryAlternatives.from(setOf(value)).refined()

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected a refined value, got $failure")
        }
}
