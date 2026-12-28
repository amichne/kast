package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAnnotationResolutionDocument
import io.github.amichne.kast.protocol.contract.QueryAnnotationsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationTypesDocument
import io.github.amichne.kast.protocol.contract.QueryFactsFailureDocument
import io.github.amichne.kast.protocol.contract.QueryModalityFactDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.query.contract.QueryFactGap
import io.github.amichne.kast.query.contract.QueryFactsFailure
import io.github.amichne.kast.query.contract.QuerySymbolFacts
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationAnnotations
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationNullability
import io.github.amichne.kast.symbol.contract.DeclarationParameter
import io.github.amichne.kast.symbol.contract.DeclarationParameterArity
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypeParameter
import io.github.amichne.kast.symbol.contract.DeclarationTypes
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryFactsProjectionTest {
    @Test
    fun `selected facts keep each compiler answer and name each gap`() {
        val expected =
            QueryDeclarationFactsDocument(
                annotations =
                    QueryAnnotationsDocument(QueryAnnotationResolutionDocument.INCOMPLETE, list(text("sample.Marker"))),
                modifiers = list(QueryModifierDocument.INLINE, QueryModifierDocument.SUSPEND),
                modality = QueryModalityFactDocument.PLUGIN_NOT_APPLIED,
                types =
                    QueryDeclarationTypesDocument(
                        context = text("(sample.Scope, kotlin.Int)"),
                        receiver = text("kotlin.String"),
                        parameters = text("<T : kotlin.Number>(kotlin.String, vararg kotlin.Int?)"),
                        result = text("kotlin.Int"),
                    ),
            )

        val returned = QuerySymbolFacts.Returned(facts())

        assertEquals(FactsProjection.Projected(expected), returned.project(fields(QuerySymbolFieldDocument.FACTS)))
        assertEquals(FactsProjection.NotSelected, returned.project(fields(QuerySymbolFieldDocument.NAME)))
    }

    @Test
    fun `a failed read leaves the field out and an absent read is refused`() {
        val output = fields(QuerySymbolFieldDocument.FACTS)
        val rejected = QuerySymbolFacts.Rejected(SymbolExactRejection.NATIVE_FAILURE)

        assertEquals(FactsProjection.Unavailable, rejected.project(output))
        val unread = FactsProjection.Rejected(FactsProjectionFailure.NOT_READ)
        assertEquals(unread, QuerySymbolFacts.Pending.project(output))
    }

    @Test
    fun `each failure has its own document value`() {
        val failures =
            QueryFactGap.entries.map { QueryFactsFailure.Unproven(it) } +
                SymbolExactRejection.entries.map { QueryFactsFailure.Rejected(it) }

        assertEquals(QueryFactsFailureDocument.entries.toList(), failures.map { it.document() }.sorted())
    }

    private fun facts(): DeclarationFacts {
        val string = type("kotlin.String", DeclarationNullability.NOT_NULL)
        return DeclarationFacts(
            annotations =
                DeclarationAnnotations.of(
                    setOf(DeclarationClassName.parse("sample.Marker").refined()),
                    DeclarationAnnotationResolution.INCOMPLETE,
                ),
            modifiers = setOf(DeclarationModifier.SUSPEND, DeclarationModifier.INLINE),
            modality = DeclarationModalityFact.PluginNotApplied,
            types =
                DeclarationTypes.Function(
                    context =
                        listOf(
                            type("sample.Scope", DeclarationNullability.NOT_NULL),
                            type("kotlin.Int", DeclarationNullability.NOT_NULL),
                        ),
                    typeParameters =
                        listOf(
                            DeclarationTypeParameter.of(
                                "T",
                                listOf(type("kotlin.Number", DeclarationNullability.NOT_NULL)),
                            )
                        ),
                    receiver = DeclarationReceiver.Present(string),
                    parameters =
                        listOf(
                            DeclarationParameter(string, DeclarationParameterArity.SINGLE),
                            DeclarationParameter(
                                type("kotlin.Int", DeclarationNullability.NULLABLE),
                                DeclarationParameterArity.VARARG,
                            ),
                        ),
                    result = type("kotlin.Int", DeclarationNullability.NOT_NULL),
                ),
        )
    }

    private fun type(name: String, nullability: DeclarationNullability): DeclarationType =
        DeclarationType.OfClass(DeclarationClassName.parse(name).refined(), emptyList(), nullability)

    private fun fields(vararg fields: QuerySymbolFieldDocument) = QueryOutputDocument.Symbols(list(*fields))

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected a refined value, got $failure")
        }
}
