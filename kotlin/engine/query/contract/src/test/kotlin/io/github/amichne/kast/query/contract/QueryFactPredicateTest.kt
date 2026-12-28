package io.github.amichne.kast.query.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationAnnotations
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationNullability
import io.github.amichne.kast.symbol.contract.DeclarationParameter
import io.github.amichne.kast.symbol.contract.DeclarationParameterArity
import io.github.amichne.kast.symbol.contract.DeclarationParameterPattern
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryFactPredicateTest {
    @Test
    fun `a parameter list selects one overload`() {
        val overload = facts(types = function(parameters = listOf("kotlin.String", "kotlin.Int")))

        assertEquals(QueryFactEvaluation.Matches, parameters("(kotlin.String, kotlin.Int)").evaluate(overload))
        assertEquals(QueryFactEvaluation.Differs, parameters("(kotlin.Int, kotlin.String)").evaluate(overload))
        assertEquals(QueryFactEvaluation.Differs, parameters("(kotlin.String)").evaluate(overload))
        assertEquals(QueryFactEvaluation.Differs, parameters("()").evaluate(overload))
        assertEquals(QueryFactEvaluation.Matches, parameters("()").evaluate(facts(types = function())))
        assertEquals(
            QueryFactEvaluation.Differs,
            parameters("()").evaluate(facts(types = DeclarationTypes.NotCallable)),
        )
    }

    @Test
    fun `an unresolved parameter leaves an overload unproven only when nothing else excludes it`() {
        val broken =
            facts(
                types =
                    DeclarationTypes.Function(
                        DeclarationReceiver.Absent,
                        listOf(parameter(DeclarationType.Unresolved), parameter(ofClass("kotlin.Int"))),
                        ofClass("kotlin.Unit"),
                    )
            )
        val unproven = QueryFactEvaluation.Unproven(QueryFactGap.TYPE_UNRESOLVED)

        assertEquals(unproven, parameters("(kotlin.String, kotlin.Int)").evaluate(broken))
        assertEquals(QueryFactEvaluation.Differs, parameters("(kotlin.String, kotlin.Long)").evaluate(broken))
        assertEquals(unproven, typeClass(QueryTypePosition.PARAMETER, "kotlin.String").evaluate(broken))
        assertEquals(
            QueryFactEvaluation.Matches,
            typeClass(QueryTypePosition.PARAMETER, "kotlin.Int").evaluate(broken),
        )
    }

    @Test
    fun `a type class reads its own position and ignores the null mark`() {
        val extension =
            facts(
                types =
                    DeclarationTypes.Function(
                        DeclarationReceiver.Present(ofClass("a.Scope")),
                        listOf(parameter(ofClass("kotlin.Int"))),
                        ofClass("kotlin.String", DeclarationNullability.NULLABLE),
                    )
            )
        val property = facts(types = DeclarationTypes.Variable(DeclarationReceiver.Absent, ofClass("kotlin.String")))
        val selected = { position: QueryTypePosition, name: String, facts: DeclarationFacts ->
            typeClass(position, name).evaluate(facts) == QueryFactEvaluation.Matches
        }

        assertEquals(true, selected(QueryTypePosition.RECEIVER, "a.Scope", extension))
        assertEquals(false, selected(QueryTypePosition.PARAMETER, "a.Scope", extension))
        assertEquals(true, selected(QueryTypePosition.RETURN, "kotlin.String", extension))
        assertEquals(true, selected(QueryTypePosition.RETURN, "kotlin.String", property))
        assertEquals(false, selected(QueryTypePosition.PARAMETER, "kotlin.String", property))
    }

    @Test
    fun `an annotation that resolved is a match although another did not resolve`() {
        val incomplete = facts(annotations = annotations(DeclarationAnnotationResolution.INCOMPLETE, "a.Marker"))

        assertEquals(QueryFactEvaluation.Matches, annotation("a.Marker").evaluate(incomplete))
        assertEquals(
            QueryFactEvaluation.Unproven(QueryFactGap.ANNOTATION_UNRESOLVED),
            annotation("a.Other").evaluate(incomplete),
        )
        assertEquals(
            QueryFactEvaluation.Differs,
            annotation("a.Other")
                .evaluate(facts(annotations = annotations(DeclarationAnnotationResolution.COMPLETE, "a.Marker"))),
        )
    }

    @Test
    fun `alternatives match one modifier and only an effective modality`() {
        val modifiers =
            QueryFactPredicate.Modifier(
                QueryAlternatives.from(setOf(DeclarationModifier.SUSPEND, DeclarationModifier.INLINE)).refined()
            )
        val open = QueryFactPredicate.Modality(QueryAlternatives.from(setOf(DeclarationModality.OPEN)).refined())

        assertEquals(
            QueryFactEvaluation.Matches,
            modifiers.evaluate(facts(modifiers = setOf(DeclarationModifier.SUSPEND, DeclarationModifier.OPERATOR))),
        )
        assertEquals(QueryFactEvaluation.Differs, modifiers.evaluate(facts()))
        assertEquals(
            QueryFactEvaluation.Matches,
            open.evaluate(facts(modality = DeclarationModalityFact.Effective(DeclarationModality.OPEN))),
        )
        assertEquals(QueryFactEvaluation.Differs, open.evaluate(facts()))
        assertEquals(
            QueryFactEvaluation.Unproven(QueryFactGap.MODALITY_PLUGIN_NOT_APPLIED),
            open.evaluate(facts(modality = DeclarationModalityFact.PluginNotApplied)),
        )
        assertEquals(
            Refinement.Rejected(QueryCollectionFailure.EMPTY),
            QueryAlternatives.from(emptySet<DeclarationModality>()),
        )
    }

    private fun facts(
        annotations: DeclarationAnnotations = annotations(DeclarationAnnotationResolution.COMPLETE),
        modifiers: Set<DeclarationModifier> = emptySet(),
        modality: DeclarationModalityFact = DeclarationModalityFact.Effective(DeclarationModality.FINAL),
        types: DeclarationTypes = function(),
    ): DeclarationFacts = DeclarationFacts(annotations, modifiers, modality, types)

    private fun annotations(resolution: DeclarationAnnotationResolution, vararg names: String) =
        DeclarationAnnotations.of(names.mapTo(linkedSetOf(), ::className), resolution)

    private fun function(parameters: List<String> = emptyList()): DeclarationTypes =
        DeclarationTypes.Function(
            DeclarationReceiver.Absent,
            parameters.map { parameter(ofClass(it)) },
            ofClass("kotlin.Unit"),
        )

    private fun parameter(type: DeclarationType) = DeclarationParameter(type, DeclarationParameterArity.SINGLE)

    private fun ofClass(name: String, nullability: DeclarationNullability = DeclarationNullability.NOT_NULL) =
        DeclarationType.OfClass(className(name), emptyList(), nullability)

    private fun parameters(raw: String) =
        QueryFactPredicate.Parameters(DeclarationParameterPattern.parseList(raw).refined())

    private fun typeClass(position: QueryTypePosition, name: String) =
        QueryFactPredicate.TypeClass(position, className(name))

    private fun annotation(name: String) = QueryFactPredicate.Annotation(className(name))

    private fun className(raw: String): DeclarationClassName = DeclarationClassName.parse(raw).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected a refined value, got $failure")
        }
}
