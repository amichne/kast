package io.github.amichne.kast.symbol.intellij

import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteCount
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryElapsedNanoseconds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryProgress
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualifications
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTimings
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWorkCount
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** A fuzzy name reads Kotlin declarations only, so Java source in its scope leaves its absence proof qualified. */
class IntellijJavaDeclarationUniverseTest {
    @Test
    fun `java source in a fuzzy scope qualifies a complete answer before enumeration starts`() {
        val events = mutableListOf<String>()
        val universe = universe(holdsJava = true, events)
        val request = fuzzy()

        val execution =
            universe.discover(scope(), request) {
                events += "enumerate"
                complete(request)
            }

        assertEquals(listOf("index", "enumerate"), events)
        val outcome = (execution as IntellijNativeDiscoveryExecution.Produced).outcome
        val qualified = outcome as SymbolDiscoveryOutcome.Qualified
        assertEquals(setOf(SymbolDiscoveryQualification.JAVA_DECLARATIONS_UNREAD), qualified.qualifications.values)
        assertEquals(SymbolDiscoveryProgress.Exhausted, qualified.progress)
        // The Kotlin rows stand; only the absence claim is withdrawn.
        assertEquals(batch(request), qualified.batch)
    }

    @Test
    fun `an existing qualification keeps its own reasons and progress`() {
        val request = fuzzy()
        val earlier =
            SymbolDiscoveryOutcome.Qualified(
                batch(request),
                SymbolDiscoveryQualifications.from(setOf(SymbolDiscoveryQualification.WORK_LIMIT_REACHED)).refined(),
            )

        val execution =
            universe(holdsJava = true).discover(scope(), request) { IntellijNativeDiscoveryExecution.Produced(earlier) }

        val qualified =
            (execution as IntellijNativeDiscoveryExecution.Produced).outcome as SymbolDiscoveryOutcome.Qualified
        assertEquals(
            setOf(
                SymbolDiscoveryQualification.WORK_LIMIT_REACHED,
                SymbolDiscoveryQualification.JAVA_DECLARATIONS_UNREAD,
            ),
            qualified.qualifications.values,
        )
        assertEquals(earlier.progress, qualified.progress)
    }

    @Test
    fun `a scope without java source stays complete`() {
        val request = fuzzy()

        val execution = universe(holdsJava = false).discover(scope(), request) { complete(request) }

        assertEquals(complete(request), execution)
    }

    @Test
    fun `selections that read java source or cannot match it never consult the index`() {
        val events = mutableListOf<String>()
        val universe = universe(holdsJava = true, events)
        val requests =
            listOf(
                fuzzy(target = SymbolDiscoveryTarget.All(SymbolNameDiscoveryKind.SYMBOL)),
                fuzzy(match = SymbolDiscoveryMatch.EXACT_NAME),
                fuzzy(kind = SymbolNameDiscoveryKind.FILE),
                fuzzy(kinds = setOf(CompilerSymbolKind.TYPE_ALIAS)),
            )

        for (request in requests) {
            assertEquals(complete(request), universe.discover(scope(), request) { complete(request) })
        }
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `a known empty scope never consults the index`() {
        val events = mutableListOf<String>()
        val request = fuzzy()

        val execution =
            universe(holdsJava = true, events).discover(scope(IntellijScopePopulation.KNOWN_EMPTY), request) {
                complete(request)
            }

        assertEquals(complete(request), execution)
        assertEquals(emptyList<String>(), events)
    }

    private fun universe(holdsJava: Boolean, events: MutableList<String> = mutableListOf()) =
        IntellijJavaDeclarationUniverse { scope ->
            assertSame(NATIVE_SCOPE, scope)
            events += "index"
            holdsJava
        }

    private fun scope(population: IntellijScopePopulation = IntellijScopePopulation.MODEL_OWNED) =
        CompiledIntellijSearchScope(
            lease = lease(),
            scope = WORKSPACE,
            sourceRoots = emptyList(),
            nativeScope = NATIVE_SCOPE,
            population = population,
        )

    private fun fuzzy(
        match: SymbolDiscoveryMatch = SymbolDiscoveryMatch.FUZZY,
        kind: SymbolNameDiscoveryKind = SymbolNameDiscoveryKind.SYMBOL,
        kinds: Set<CompilerSymbolKind>? = null,
        target: SymbolDiscoveryTarget.All? = null,
    ): SymbolDiscoveryRequest {
        val budget =
            SymbolDiscoveryBudget(
                ResourceBudget(
                    ResultLimit.parse(10).refined(),
                    WorkUnitLimit.parse(100L).refined(),
                    ElapsedTimeLimitMillis.parse(100L).refined(),
                ),
                SymbolDiscoveryByteLimit.parse(10_000L).refined(),
            )
        val constraints =
            SymbolDiscoveryConstraints(null, null, kinds?.let { SymbolDiscoveryDeclarationKinds.from(it).refined() })
        val scope = SymbolSearchScopeRequest(lease(), WORKSPACE)
        return if (target != null) SymbolDiscoveryRequest(scope, target, budget, constraints)
        else
            SymbolDiscoveryRequest(
                scope,
                SymbolDiscoveryTarget.Name(
                    kind,
                    SymbolDiscoveryPattern.parse("Bean").refined(),
                    match,
                    SymbolLocalDeclarationPolicy.EXCLUDE,
                ),
                budget,
                constraints,
            )
    }

    private fun batch(request: SymbolDiscoveryRequest): SymbolDiscoveryBatch =
        SymbolDiscoveryBatch.create(
                request,
                emptyList(),
                SymbolDiscoveryByteCount.parse(0).refined(),
                SymbolDiscoveryWorkCount.parse(1L).refined(),
                SymbolDiscoveryTimings(
                    SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                    SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                ),
            )
            .refined()

    private fun complete(request: SymbolDiscoveryRequest): IntellijNativeDiscoveryExecution =
        IntellijNativeDiscoveryExecution.Produced(SymbolDiscoveryOutcome.Complete(batch(request)))

    private companion object {
        val NATIVE_SCOPE: GlobalSearchScope = GlobalSearchScope.EMPTY_SCOPE
        val WORKSPACE =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_ONLY,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
    }
}
