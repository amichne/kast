package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind

/**
 * An enum entry is a declaration of its own kind. A name selection that includes [ALL_KINDS] selects a Kotlin entry or
 * a Java enum constant as a candidate. Kinds without the entry family prove the entry outside the selection, so the
 * classlike family that native indexes share with entries never qualifies the result.
 */
class EnumEntrySelectionNativeTest : DeclarationSelectionNativeFixture() {
    fun testEnumEntryNameSelectsTheEntry() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("Outcome.kt"), discover().completeFiles())
        }
    }

    fun testSameNamePropertyIsSelectedBesideTheEnumEntry() {
        prepareSources(
            mapOf(
                "Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n",
                "Codes.kt" to "package sample\n\nval $TARGET: Int = 1\n",
            )
        )
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("Codes.kt", "Outcome.kt"), discover().completeFiles())
        }
    }

    fun testJavaEnumConstantIsSelected() {
        prepareSources(mapOf("Mode.java" to "package sample;\n\npublic enum Mode { $TARGET, ACCEPTED }\n"))
        ApplicationManager.getApplication().runReadAction {
            assertEquals(listOf("Mode.java"), discover().completeFiles())
        }
    }

    fun testKindsWithoutTheEntryFamilyProveTheEntryOutsideTheSelection() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        val kindSets =
            listOf(
                setOf(CompilerSymbolKind.CLASSLIKE),
                ALL_KINDS - CompilerSymbolKind.ENUM_ENTRY,
            )
        ApplicationManager.getApplication().runReadAction {
            for (kinds in kindSets) {
                assertEquals("$kinds", emptyList<String>(), discover(kinds).completeFiles())
            }
        }
    }

    fun testScopedAndDirectoryRoutesSelectTheEntryToo() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        val routes =
            listOf(
                Route(ALL_KINDS, SymbolDiscoveryMatch.FUZZY, directory = null),
                Route(ALL_KINDS, SymbolDiscoveryMatch.EXACT_NAME, directory = "src"),
            )
        ApplicationManager.getApplication().runReadAction {
            for (route in routes) {
                val outcome = discover(route.kinds, route.match, route.directory)
                assertEquals("$route", listOf("Outcome.kt"), outcome.completeFiles())
            }
        }
    }

    fun testAllSelectionIncludesEntriesOnlyWithTheirKind() {
        prepareSources(mapOf("Outcome.kt" to "package sample\n\nenum class Outcome { $TARGET, ACCEPTED }\n"))
        val all = SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL)
        ApplicationManager.getApplication().runReadAction {
            assertEquals(
                listOf("ACCEPTED", TARGET, "Outcome"),
                discover(ALL_KINDS, target = all).completeNames(),
            )
            assertEquals(
                listOf("Outcome"),
                discover(ALL_KINDS - CompilerSymbolKind.ENUM_ENTRY, target = all).completeNames(),
            )
        }
    }

    /** A complete selection, as the sorted file names of its candidates, all named [TARGET]. */
    private fun SymbolDiscoveryOutcome.completeFiles(): List<String> {
        assertTrue(toString(), this is SymbolDiscoveryOutcome.Complete)
        val candidates = (this as SymbolDiscoveryOutcome.Complete).batch.candidates
        assertEquals(candidates.map { TARGET }, candidates.map { it.name.value })
        return candidates.map { it.location.file.stableValue.substringAfterLast('/') }.sorted()
    }

    private data class Route(
        val kinds: Set<CompilerSymbolKind>,
        val match: SymbolDiscoveryMatch,
        val directory: String?,
    )
}
