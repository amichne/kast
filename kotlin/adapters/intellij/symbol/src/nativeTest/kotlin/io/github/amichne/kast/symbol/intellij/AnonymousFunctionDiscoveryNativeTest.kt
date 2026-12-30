package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind

/** An anonymous function is an expression, as a lambda is, so a list of all functions is complete without it. */
class AnonymousFunctionDiscoveryNativeTest : DeclarationSelectionNativeFixture() {
    fun testAnonymousFunctionsLeaveTheListOfAllFunctionsComplete() {
        prepareSources(
            mapOf(
                "Renderer.kt" to
                    """
                    package sample

                    fun returned() = fun(value: Int): Int { return value }

                    fun held(): Int {
                        val run = fun(): Int {
                            fun inside() = 1
                            return inside()
                        }
                        return run()
                    }

                    fun passed() = listOf(1).map(fun(value: Int) = value)
                    """
                        .trimIndent()
            )
        )
        assertEquals(listOf("held", "inside", "passed", "returned"), allFunctions().completeNames())
    }

    fun testADeclarationWithoutItsNameKeepsTheListOpen() {
        prepareSources(mapOf("Broken.kt" to "package sample\n\nfun named() = 1\n\nfun (value: Int) = value\n"))
        val outcome = allFunctions()
        assertTrue(outcome.toString(), outcome is SymbolDiscoveryOutcome.Qualified)
        assertEquals(
            setOf(SymbolDiscoveryQualification.UNSUPPORTED_ITEM),
            (outcome as SymbolDiscoveryOutcome.Qualified).qualifications.values,
        )
    }

    private fun allFunctions(): SymbolDiscoveryOutcome =
        ApplicationManager.getApplication().runReadAction<SymbolDiscoveryOutcome> {
            discover(
                setOf(CompilerSymbolKind.FUNCTION),
                target = SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL),
            )
        }
}
