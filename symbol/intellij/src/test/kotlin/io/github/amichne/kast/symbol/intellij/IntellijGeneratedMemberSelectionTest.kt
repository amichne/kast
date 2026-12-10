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
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDeclarationKinds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryElapsedNanoseconds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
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
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** An exact name the compiler generates for a class in the selected file is not reported as absent. */
class IntellijGeneratedMemberSelectionTest {
    @Test
    fun `a data class generates a component for each primary property and its copy and object members`() {
        val pair = IntellijGeneratedMemberOwner(data = true, enum = false, primaryProperties = 2)

        for (name in listOf("component1", "component2", "copy", "equals", "hashCode", "toString")) {
            assertEquals(CompilerSymbolKind.FUNCTION, pair.generatedKind(name), name)
        }
        for (name in
            listOf(
                "component0",
                "component3",
                "component01",
                "component+1",
                "componentX",
                "component",
                "values",
                "entries",
                "other",
            )) {
            assertNull(pair.generatedKind(name), name)
        }
    }

    @Test
    fun `a data class that extends a class may inherit its object members, so they are not claimed`() {
        val child = IntellijGeneratedMemberOwner(data = true, enum = false, primaryProperties = 1, extendsClass = true)

        for (name in listOf("equals", "hashCode", "toString")) assertNull(child.generatedKind(name), name)
        assertEquals(CompilerSymbolKind.FUNCTION, child.generatedKind("component1"))
        assertEquals(CompilerSymbolKind.FUNCTION, child.generatedKind("copy"))
    }

    @Test
    fun `an enum class generates its values members and a plain class generates none`() {
        val enum = IntellijGeneratedMemberOwner(data = false, enum = true, primaryProperties = 1)
        val plain = IntellijGeneratedMemberOwner(data = false, enum = false, primaryProperties = 2)
        val dataObject = IntellijGeneratedMemberOwner(data = true, enum = false, primaryProperties = 0)

        assertEquals(CompilerSymbolKind.FUNCTION, enum.generatedKind("values"))
        assertEquals(CompilerSymbolKind.FUNCTION, enum.generatedKind("valueOf"))
        assertEquals(CompilerSymbolKind.PROPERTY, enum.generatedKind("entries"))
        assertNull(enum.generatedKind("component1"))
        for (name in listOf("component1", "copy", "equals", "values")) assertNull(plain.generatedKind(name), name)
        assertEquals(CompilerSymbolKind.FUNCTION, dataObject.generatedKind("toString"))
        assertNull(dataObject.generatedKind("copy"))
        assertNull(dataObject.generatedKind("component1"))
    }

    @Test
    fun `an empty exact selection in one file is rejected when the compiler generates the name there`() {
        val probes = mutableListOf<Probe>()
        val request = exact()

        val execution = selection(generates = true, probes).discover(scope(), request) { complete(request) }

        assertEquals(
            IntellijNativeDiscoveryExecution.Rejected(IntellijNativeDiscoveryRejection.NAME_COMPILER_GENERATED),
            execution,
        )
        assertEquals(
            listOf(
                Probe(
                    Path.of("/workspace/src/GroupInfo.kt"),
                    "component1",
                    setOf(CompilerSymbolKind.FUNCTION),
                    SymbolLocalDeclarationPolicy.EXCLUDE,
                )
            ),
            probes,
        )
    }

    @Test
    fun `a name the compiler does not generate keeps its complete empty answer`() {
        val request = exact()

        val execution = selection(generates = false).discover(scope(), request) { complete(request) }

        assertEquals(complete(request), execution)
    }

    @Test
    fun `selections that cannot name one generated member never consult the file`() {
        val probes = mutableListOf<Probe>()
        val selection = selection(generates = true, probes)
        val requests =
            listOf(
                exact(match = SymbolDiscoveryMatch.FUZZY),
                exact(kind = SymbolNameDiscoveryKind.CLASS),
                exact(directory = null),
            )

        for (request in requests) {
            assertEquals(complete(request), selection.discover(scope(), request) { complete(request) })
        }
        val request = exact()
        val qualified =
            IntellijNativeDiscoveryExecution.Produced(
                SymbolDiscoveryOutcome.Qualified(
                    batch(request),
                    SymbolDiscoveryQualifications.from(setOf(SymbolDiscoveryQualification.WORK_LIMIT_REACHED))
                        .refined(),
                )
            )
        assertEquals(qualified, selection.discover(scope(), request) { qualified })
        assertEquals(emptyList<Probe>(), probes)
    }

    private data class Probe(
        val file: Path,
        val name: String,
        val kinds: Set<CompilerSymbolKind>,
        val locals: SymbolLocalDeclarationPolicy,
    )

    private fun selection(generates: Boolean, probes: MutableList<Probe> = mutableListOf()) =
        IntellijGeneratedMemberSelection { _, file, name, kinds, locals, _ ->
            probes += Probe(file, name, kinds, locals)
            generates
        }

    private fun scope() =
        CompiledIntellijSearchScope(
            lease = lease(),
            scope = WORKSPACE,
            sourceRoots = emptyList(),
            nativeScope = GlobalSearchScope.EMPTY_SCOPE,
        )

    private fun exact(
        match: SymbolDiscoveryMatch = SymbolDiscoveryMatch.EXACT_NAME,
        kind: SymbolNameDiscoveryKind = SymbolNameDiscoveryKind.SYMBOL,
        directory: String? = "src/GroupInfo.kt",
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
            SymbolDiscoveryConstraints(
                directory?.let {
                    SymbolDiscoveryDirectoryConstraint(
                        SymbolDiscoveryDirectory.parse(it).refined(),
                        SymbolDiscoveryContainment.DESCENDANTS,
                    )
                },
                null,
                SymbolDiscoveryDeclarationKinds.from(setOf(CompilerSymbolKind.FUNCTION)).refined(),
            )
        return SymbolDiscoveryRequest(
            SymbolSearchScopeRequest(lease(), WORKSPACE),
            SymbolDiscoveryTarget.Name(
                kind,
                SymbolDiscoveryPattern.parse("component1").refined(),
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
        val WORKSPACE =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_ONLY,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
    }
}
