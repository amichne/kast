package io.github.amichne.kast.symbol.intellij

import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.Processor
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.IdFilter
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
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
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativeSymbolDedupReviewRegressionTest {
    @Test
    fun `duplicate discovery event at the record limit preserves exact coverage`() {
        val request = discoveryRequest()
        val file = LightVirtualFile("ReviewItem.kt")
        val item = FakeItem("ReviewItem")
        val scope = acceptingScope()
        val query =
            IntellijNativeDiscoveryQuery(
                itemFile = { IntellijDiscoveryItemFileResult.Found(file) },
                projector = { candidateRequest, _, _ ->
                    val resultKind = (candidateRequest.target as SymbolDiscoveryTarget.Name).resultKind
                    SymbolDiscoveryCandidate.fromBoundary(
                        kind = resultKind,
                        rawName = item.candidateName,
                        lease = candidateRequest.scope.lease,
                        nativePath = Path.of("/workspace/src/ReviewItem.kt"),
                        virtualFileUrl = file.url,
                        rawOffset = 7,
                    )
                },
                environmentState = { IntellijDiscoveryEnvironmentState.READY },
                cancellationCheck = {},
                clock = FixedDiscoveryClock,
            )

        val execution =
            query.discover(
                compiledScope = compiledScope(request, scope),
                request = request,
                contributors = listOf(DuplicateContributor(item)),
            ) as IntellijNativeDiscoveryExecution.Produced

        val complete = execution.outcome as SymbolDiscoveryOutcome.Complete
        assertEquals(1, complete.batch.candidates.size)
    }

    private fun discoveryRequest(): SymbolDiscoveryRequest =
        SymbolDiscoveryRequest(
            scope = SymbolSearchScopeRequest(lease(), workspaceScope()),
            target =
                SymbolDiscoveryTarget.Name(
                    kind = SymbolNameDiscoveryKind.SYMBOL,
                    pattern = SymbolDiscoveryPattern.parse("ReviewItem").refined(),
                    match = SymbolDiscoveryMatch.FUZZY,
                    locals = SymbolLocalDeclarationPolicy.INCLUDE,
                ),
            budget =
                SymbolDiscoveryBudget(
                    resources =
                        ResourceBudget(
                            resultLimit = ResultLimit.parse(1).refined(),
                            workUnitLimit = WorkUnitLimit.parse(20L).refined(),
                            elapsedTimeLimit = ElapsedTimeLimitMillis.parse(1_000L).refined(),
                        ),
                    returnedBytes = SymbolDiscoveryByteLimit.parse(10_000L).refined(),
                ),
        )

    private fun compiledScope(
        request: SymbolDiscoveryRequest,
        scope: GlobalSearchScope,
    ) =
        CompiledIntellijSearchScope(
            lease = request.scope.lease,
            scope = request.scope.scope,
            sourceRoots = emptyList(),
            nativeScope = scope,
        )

    private fun acceptingScope(): GlobalSearchScope =
        object : GlobalSearchScope() {
            override fun contains(file: VirtualFile): Boolean = true

            override fun isSearchInModuleContent(aModule: Module): Boolean = true

            override fun isSearchInLibraries(): Boolean = false
        }

    private fun workspaceScope() =
        SymbolSearchScope.Workspace(
            sourceKinds = SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
            generatedSources = SymbolGeneratedSourcePolicy.INCLUDE,
            libraries = SymbolLibraryPolicy.EXCLUDE,
        )

    private fun lease() =
        SemanticReadLease(
            workspaceRoot = workspaceRoot(),
            generation = readTestGeneration(31L).refined(),
        )

    private fun workspaceRoot() = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

    private class DuplicateContributor(private val item: FakeItem) : ChooseByNameContributorEx {
        override fun processNames(
            processor: Processor<in String>,
            scope: GlobalSearchScope,
            filter: IdFilter?,
        ) {
            processor.process(item.candidateName)
        }

        override fun processElementsWithName(
            name: String,
            processor: Processor<in NavigationItem>,
            parameters: FindSymbolParameters,
        ) {
            processor.process(item)
            processor.process(item)
        }
    }

    private data class FakeItem(val candidateName: String) : NavigationItem {
        override fun getName(): String = candidateName

        override fun getPresentation(): ItemPresentation? = null
    }

    private data object FixedDiscoveryClock : IntellijDiscoveryNanoClock {
        override fun now(): Long = 1L
    }

    private fun <T, E> Refinement<T, E>.refined(): T = (this as Refinement.Refined<T>).value
}
