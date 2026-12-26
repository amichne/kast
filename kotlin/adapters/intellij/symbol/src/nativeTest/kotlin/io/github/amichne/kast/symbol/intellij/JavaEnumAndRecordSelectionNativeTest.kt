package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind

/** Java enums, records, constants, components and members are declarations, each of one kind. */
class JavaEnumAndRecordSelectionNativeTest : DeclarationSelectionNativeFixture() {
    fun testAllSelectionHoldsEachDeclarationOnce() {
        prepareSources(mapOf("Code.java" to ENUM, "Span.java" to RECORD))
        val all = SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL)
        val expected =
            mapOf(
                CompilerSymbolKind.CLASSLIKE to listOf("Code", "Span"),
                CompilerSymbolKind.CONSTRUCTOR to listOf("Code", "Span"),
                CompilerSymbolKind.ENUM_ENTRY to listOf("HIGH", "LOW"),
                CompilerSymbolKind.FUNCTION to listOf("end", "own", "weight", "weight"),
                CompilerSymbolKind.PROPERTY to listOf("end", "made", "start", "weight"),
            )
        ApplicationManager.getApplication().runReadAction {
            assertEquals(expected, expected.keys.associateWith { discover(setOf(it), target = all).completeNames() })
        }
    }

    fun testExactNameSelectsAComponentAndAWrittenAccessor() {
        prepareSources(mapOf("Span.java" to RECORD))
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("start"), discover(target = named("start")).completeNames())
            assertEquals(listOf("end", "end"), discover(target = named("end")).completeNames())
            assertEquals(listOf("Span"), discover(target = named("Span")).completeNames())
        }
    }

    fun testAnAnnotationTypeLeavesTheSelectionOpen() {
        prepareSources(mapOf("Mark.java" to "package sample;\n\npublic @interface Mark { int level(); }\n"))
        ApplicationManager.getApplication().runReadAction {
            val outcome = discover(target = SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL))
            assertTrue(outcome.toString(), outcome is SymbolDiscoveryOutcome.Qualified)
        }
    }

    private companion object {
        val ENUM =
            """
            package sample;

            public enum Code {
                LOW(1) {
                    @Override int weight() { return own(); }
                    private int own() { return 1; }
                },
                HIGH(2);

                private final int weight;

                Code(int weight) { this.weight = weight; }

                int weight() { return weight; }
            }
            """
                .trimIndent()

        val RECORD =
            """
            package sample;

            public record Span(int start, int end) {
                static int made = 0;

                public Span { made++; }

                @Override public int end() { return end; }
            }
            """
                .trimIndent()
    }
}
