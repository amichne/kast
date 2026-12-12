package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightVirtualFile
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.ConstrainedSymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackage
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.symbol.intellij.SymbolDiscoveryTest.FakeContributor
import io.github.amichne.kast.symbol.intellij.SymbolDiscoveryTest.FakeItem
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * An enum entry is a declaration of kind [CompilerSymbolKind.ENUM_ENTRY]. A name selection whose kinds include it
 * selects the entry; kinds without it filter the entry before it consumes pending or result capacity, and its package
 * check stays outside native index callbacks.
 */
class EnumEntryNameDiscoveryTest {
    @Test
    fun `a name that matches an enum entry selects the entry`() {
        val scenario = Scenario(name(), listOf(FakeItem(TARGET, "Outcome")), enumEntries = setOf("Outcome"))
        val outcome = scenario.execute()
        assertTrue(outcome is SymbolDiscoveryOutcome.Complete, outcome.toString())
        assertEquals(listOf(TARGET), outcome.candidateNames())
        assertEquals(listOf("Outcome"), scenario.projected)
    }

    @Test
    fun `enum entries outside the requested kinds leave the result capacity to a selected property`() {
        val entries = List(5) { FakeItem(TARGET, "Outcome$it") }
        val scenario =
            Scenario(
                name(resultLimit = 1, kinds = KINDS_WITHOUT_ENTRIES),
                entries + FakeItem(TARGET, "Codes"),
                enumEntries = entries.mapTo(linkedSetOf(), FakeItem::identity),
                properties = setOf("Codes"),
            )
        val outcome = scenario.execute()
        assertTrue(outcome is SymbolDiscoveryOutcome.Complete, outcome.toString())
        val candidates = (outcome as SymbolDiscoveryOutcome.Complete).batch.candidates
        assertEquals(listOf(TARGET), candidates.map { it.name.value })
        assertTrue(candidates.single().location.file.stableValue.endsWith("/src/Codes.kt"))
        assertEquals(listOf("Codes"), scenario.projected)
    }

    @Test
    fun `an all selection filters enum entries before the result capacity of other selected kinds`() {
        val entries = List(5) { FakeItem("Entry$it") }
        val scenario =
            Scenario(
                request(
                    SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL),
                    resultLimit = 1,
                    KINDS_WITHOUT_ENTRIES,
                ),
                entries + FakeItem("ZProperty"),
                enumEntries = entries.mapTo(linkedSetOf(), FakeItem::identity),
                properties = setOf("ZProperty"),
            )
        val outcome = scenario.execute()
        assertTrue(outcome is SymbolDiscoveryOutcome.Complete, outcome.toString())
        assertEquals(listOf("ZProperty"), outcome.candidateNames())
        assertEquals(listOf("ZProperty"), scenario.projected)
    }

    @Test
    fun `an enum entry owes its package check until native callbacks end`() {
        val cases = listOf("sample.codes" to listOf(TARGET), "sample.other" to emptyList())
        for ((entryPackage, expected) in cases) {
            val scenario =
                Scenario(
                    name(packageName = "sample.codes"),
                    listOf(FakeItem(TARGET, "Outcome")),
                    enumEntries = setOf("Outcome"),
                    packages = mapOf("Outcome" to entryPackage),
                )
            val outcome = scenario.execute()
            assertTrue(outcome is SymbolDiscoveryOutcome.Complete, "$entryPackage: $outcome")
            assertEquals(expected, outcome.candidateNames(), entryPackage)
            assertEquals(1, scenario.packageReads, entryPackage)
        }
    }

    /** Native supply of [items] by name; classification, files and packages are explicit per item identity. */
    private class Scenario(
        private val request: SymbolDiscoveryRequest,
        items: List<FakeItem>,
        private val enumEntries: Set<String>,
        private val properties: Set<String> = emptySet(),
        private val packages: Map<String, String> = emptyMap(),
    ) {
        val projected = mutableListOf<String>()
        var packageReads = 0
            private set

        private val files = items.associateWith { LightVirtualFile("/workspace/src/${it.identity}.kt") }
        private val nativeScope =
            object : GlobalSearchScope() {
                override fun contains(file: VirtualFile): Boolean = file in files.values

                override fun isSearchInModuleContent(aModule: Module): Boolean = true

                override fun isSearchInLibraries(): Boolean = false
            }
        private val contributor =
            FakeContributor(
                items.map(FakeItem::candidateName).distinct(),
                items.groupBy(FakeItem::candidateName),
                false,
            )
        private val query =
            IntellijNativeDiscoveryQuery(
                itemFile = { item -> IntellijDiscoveryItemFileResult.Found(files.getValue(item as FakeItem)) },
                projector = { discoveryRequest, item, file ->
                    projected += (item as FakeItem).identity
                    SymbolDiscoveryCandidate.fromBoundary(
                        SymbolDiscoveryKind.SYMBOL,
                        item.candidateName,
                        discoveryRequest.scope.lease,
                        Path.of(file.path),
                        file.url,
                        0,
                    )
                },
                itemCompilerKind = { item ->
                    val identity = (item as FakeItem).identity
                    when (identity) {
                        in enumEntries -> IntellijDiscoveryItemCompilerKindResult.Found(CompilerSymbolKind.ENUM_ENTRY)
                        in properties -> IntellijDiscoveryItemCompilerKindResult.Found(CompilerSymbolKind.PROPERTY)
                        else -> IntellijDiscoveryItemCompilerKindResult.Unsupported
                    }
                },
                itemPackage = { item ->
                    assertTrue(!contributor.processingElements, "package PSI must not run inside index callbacks")
                    packageReads += 1
                    packages[(item as FakeItem).identity]?.let(IntellijPackageEvidence::Known)
                        ?: IntellijPackageEvidence.Unavailable
                },
                environmentState = { IntellijDiscoveryEnvironmentState.READY },
                cancellationCheck = {},
                clock = IntellijDiscoveryStepClock(),
            )

        fun execute(): SymbolDiscoveryOutcome {
            val scope = CompiledIntellijSearchScope(request.scope.lease, request.scope.scope, emptyList(), nativeScope)
            return (query.discover(scope, request, listOf(contributor)) as IntellijNativeDiscoveryExecution.Produced)
                .outcome
        }
    }

    private fun SymbolDiscoveryOutcome.candidateNames(): List<String> =
        when (this) {
            is SymbolDiscoveryOutcome.Complete -> batch.candidates
            is SymbolDiscoveryOutcome.Qualified -> batch.candidates
        }.map { it.name.value }

    private companion object {
        const val TARGET = "MIGRATION_REJECTED"

        val KINDS_WITHOUT_ENTRIES = CompilerSymbolKind.entries.toSet() - CompilerSymbolKind.ENUM_ENTRY

        fun name(
            resultLimit: Int = 10,
            packageName: String? = null,
            kinds: Set<CompilerSymbolKind> = CompilerSymbolKind.entries.toSet(),
        ): SymbolDiscoveryRequest =
            request(
                SymbolDiscoveryTarget.Name(
                    kind = SymbolNameDiscoveryKind.SYMBOL,
                    pattern = SymbolDiscoveryPattern.parse(TARGET).refined(),
                    match = SymbolDiscoveryMatch.EXACT_NAME,
                    locals = SymbolLocalDeclarationPolicy.INCLUDE,
                ),
                resultLimit,
                kinds,
                packageName,
            )

        fun request(
            target: ConstrainedSymbolDiscoveryTarget,
            resultLimit: Int,
            kinds: Set<CompilerSymbolKind>,
            packageName: String? = null,
        ) =
            SymbolDiscoveryRequest(
                scope =
                    SymbolSearchScopeRequest(
                        SemanticReadLease(
                            CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined(),
                            readTestGeneration(1L).refined(),
                        ),
                        SymbolSearchScope.Workspace(
                            SymbolSourceKindPolicy.PRODUCTION_ONLY,
                            SymbolGeneratedSourcePolicy.EXCLUDE,
                            SymbolLibraryPolicy.EXCLUDE,
                        ),
                    ),
                target = target,
                budget =
                    SymbolDiscoveryBudget(
                        ResourceBudget(
                            ResultLimit.parse(resultLimit).refined(),
                            WorkUnitLimit.parse(100L).refined(),
                            ElapsedTimeLimitMillis.parse(60_000L).refined(),
                        ),
                        SymbolDiscoveryByteLimit.parse(100_000L).refined(),
                    ),
                constraints =
                    SymbolDiscoveryConstraints(
                        directory = null,
                        packageName =
                            packageName?.let {
                                SymbolDiscoveryPackageConstraint(
                                    SymbolDiscoveryPackage.parse(it).refined(),
                                    SymbolDiscoveryContainment.DIRECT,
                                )
                            },
                        declarationKinds = SymbolDiscoveryDeclarationKinds.from(kinds).refined(),
                    ),
            )

        fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error("Fixture rejected: $failure")
            }
    }
}
