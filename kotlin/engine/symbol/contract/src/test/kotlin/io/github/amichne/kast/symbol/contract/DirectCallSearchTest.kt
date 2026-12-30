package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DirectCallSearchTest {
    private val found = DirectCallSearch.FindsEachCall
    private val converted = DirectCallSearch.CanMissCalls(DirectCallGap.STRING_CONVERSION)
    private val compared = DirectCallSearch.CanMissCalls(DirectCallGap.EQUALITY)

    @Test
    fun `a selected function has the answer of its signature`() {
        val expected =
            mapOf(
                ("call" to "()") to found,
                ("toString" to "()") to converted,
                ("toString" to "(kotlin.Int)") to found,
                ("toString" to "[kotlin.Int]()") to found,
                ("hashCode" to "()") to compared,
                ("equals" to "(kotlin.Any?)") to compared,
                ("equals" to "(kotlin.Any!)") to compared,
                ("equals" to "(sample.Service)") to found,
            )

        assertEquals(
            expected,
            expected.mapValues { (function, _) -> ofSelected(function.first, stated(function.second)) },
        )
    }

    @Test
    fun `a signature without proof can have implicit calls`() {
        assertEquals(converted, ofSelected("toString", DeclarationOverload.Unstated))
        assertEquals(compared, ofSelected("equals", DeclarationOverload.Unstated))
        assertEquals(found, ofSelected("call", DeclarationOverload.Unstated))
    }

    private fun ofSelected(name: String, overload: DeclarationOverload): DirectCallSearch {
        val selection = selection(name = name)
        val evidence = evidence(selection, parameterType = "kotlin/String", overload = overload)
        return DirectCallSearch.of(SymbolSelector.issue(selection, evidence).refined())
    }

    private fun stated(text: String): DeclarationOverload =
        DeclarationOverload.restore(CompilerSymbolKind.FUNCTION, text).refined()

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}
