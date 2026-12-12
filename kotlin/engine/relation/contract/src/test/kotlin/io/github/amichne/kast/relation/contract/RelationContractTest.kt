package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBudget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteCount
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryByteLimit
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidate
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateLocation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryElapsedNanoseconds
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPattern
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTimings
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWorkCount
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolLocalDeclarationPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class RelationContractTest {
    @Test
    fun `explicit expansion binds the domain separately from the seed`() {
        val selector = selector(exactFile = true)
        val workspace =
            SymbolSearchScope.Workspace(
                selector.scope.sourceKinds,
                selector.scope.generatedSources,
                SymbolLibraryPolicy.EXCLUDE,
            )
        val boundary = RelationSearchBoundary.Explicit(workspace)
        val read =
            RelationRequest.start(selector, RelationMeaning.Callees, request(RelationMeaning.Callees).budget, boundary)
        assertSame(selector.scope, read.subject.scope)
        assertEquals(workspace, read.searchScope)
        assertEquals(boundary, read.boundary)
        assertNotEquals(RelationScopeFingerprint.from(read.subject), read.scopeFingerprint)
        assertNotEquals(
            RelationScopeFingerprint.from(read.subject, RelationSearchBoundary.WORKSPACE_EXPANSION),
            read.scopeFingerprint,
        )
    }

    @Test
    fun `workspace expansion retains subject proof while admitting a different file endpoint`() {
        val selector = selector(exactFile = true)
        val request =
            RelationRequest.start(
                selector,
                RelationMeaning.Callees,
                request(RelationMeaning.Callees).budget,
                RelationSearchBoundary.WORKSPACE_EXPANSION,
            )
        assertSame(
            selector,
            (request.subject as io.github.amichne.kast.relation.contract.RelationEndpoint.Subject).selector,
        )
        assertSame(selector.scope, request.subject.scope)
        assertInstanceOf(SymbolSearchScope.Workspace::class.java, request.searchScope)
        val otherFile = nativeFile(selector.lease, "other", Path.of("/workspace/other/Other.kt"))
        val evidence =
            CompilerGroundedSymbolEvidence.fromBoundary(
                    otherFile,
                    0,
                    10,
                    "other",
                    "other.Other.other",
                    CompilerSymbolKind.FUNCTION,
                    CanonicalCompilerSignature.function("other.Other.other", null, emptyList(), emptyList(), 0)
                        .refined(),
                )
                .refined()
        val endpoint =
            RelationEndpoint.resolve(selector.lease, request.searchScope, evidence, request.searchConstraints).refined()
        val fact =
            RelationFact.create(
                    request,
                    request.subject,
                    endpoint,
                    RelationOccurrence.fromBoundary(selector.file, 41, 42).refined(),
                    RelationProvenance.K2_AUTHORED_SOURCE,
                )
                .refined()
        assertSame(request.subject, fact.source)
        assertSame(endpoint, fact.target)
    }

    @Test
    fun `the public workspace domain from a narrowed endpoint searches production and test sources`() {
        val selector = selector(exactFile = true)
        val productionOnly =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_ONLY,
                SymbolGeneratedSourcePolicy.INCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
        val implementationFile = nativeFile(selector.lease, "impl", Path.of("/workspace/main/Impl.kt"))
        val evidence =
            CompilerGroundedSymbolEvidence.fromBoundary(
                    implementationFile,
                    0,
                    10,
                    "save",
                    "demo.DiskStore.save",
                    CompilerSymbolKind.FUNCTION,
                    CanonicalCompilerSignature.function("demo.DiskStore.save", null, emptyList(), emptyList(), 0)
                        .refined(),
                )
                .refined()
        val narrowed =
            RelationEndpoint.resolve(
                    selector.lease,
                    productionOnly,
                    evidence,
                    io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints.None,
                )
                .refined()

        val callers =
            RelationRequest.start(
                narrowed,
                RelationMeaning.Callers,
                request(RelationMeaning.Callers).budget,
                RelationSearchBoundary.WORKSPACE_SOURCES,
            )

        // Test sources return; the subject's generated-source policy stays.
        assertEquals(
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.INCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            ),
            callers.searchScope,
        )
        assertSame(productionOnly, callers.subject.scope)
    }

    @Test
    fun `a continuation cannot change its search boundary even with the same subject`() {
        val selector = selector(exactFile = true)
        val retained =
            RelationRequest.start(selector, RelationMeaning.References, request(RelationMeaning.References).budget)
        val expanded =
            RelationRequest.start(
                selector,
                retained.meaning,
                retained.budget,
                RelationSearchBoundary.WORKSPACE_EXPANSION,
            )
        assertNotEquals(retained.scopeFingerprint, expanded.scopeFingerprint)
        val batch =
            RelationBatch.create(
                    expanded,
                    emptyList(),
                    RelationByteCount.parse(0).refined(),
                    RelationWorkCount.parse(0).refined(),
                    RelationResultCount.parse(0).refined(),
                )
                .refined()
        val state = pendingReferences(expanded)
        val cursor = state.providerCursor
        val compiled =
            RelationCompilation.qualifiedResumable(batch, setOf(RelationLimitation.RESULT_LIMIT_REACHED), cursor, state)
                .refined()
        val continuation = (compiled.coverage as RelationIncompleteCoverage.Resumable).continuation
        assertThrows(UnsupportedOperationException::class.java) {
            (continuation.retainedLimitations as MutableSet<RelationLimitation>).add(
                RelationLimitation.UNRESOLVED_TARGET
            )
        }
        val resumed = RelationRequest.resume(selector, expanded.meaning, expanded.budget, continuation)
        assertEquals(RelationResumeFailure.SCOPE_MISMATCH, (resumed as Refinement.Rejected).failure)
    }

    @Test
    fun `related endpoint preserves the exact compiler identity fingerprint`() {
        val selector = selector()
        val description = SymbolDescription.from(selector)
        val evidence =
            CompilerGroundedSymbolEvidence.fromBoundary(
                    selector.file,
                    selector.range.startInclusive,
                    selector.range.endExclusive,
                    selector.name.value,
                    "sample.Subject.run",
                    selector.kind,
                    description.signature,
                )
                .refined()

        val endpoint =
            RelationEndpoint.resolve(
                    selector.lease,
                    selector.scope,
                    evidence,
                )
                .refined()

        assertEquals(selector.fingerprint.value, endpoint.fingerprint.value)
    }

    @Test
    fun `related endpoint rejects changed compiler identity during revalidation`() {
        val selector = selector()
        val subject = RelationEndpoint.subject(selector)
        val endpoint = related(subject)
        val changed =
            CompilerGroundedSymbolEvidence.fromBoundary(
                    endpoint.file,
                    endpoint.range.startInclusive,
                    endpoint.range.endExclusive,
                    endpoint.name.value,
                    "sample.Related.run",
                    endpoint.kind,
                    CanonicalCompilerSignature.function(
                            "sample.Related.run",
                            null,
                            emptyList(),
                            emptyList(),
                            1,
                        )
                        .refined(),
                )
                .refined()

        val result = RevalidatedRelationEndpoint.validate(endpoint, changed)

        assertEquals(
            RelationEndpointRevalidationFailure.DECLARATION_MOVED_OR_CHANGED,
            (result as Refinement.Rejected).failure,
        )
    }

    @Test
    fun `closed meaning fixes subject orientation`() {
        val request = request(RelationMeaning.Callees)
        val subject = request.subject
        val occurrence = RelationOccurrence.fromBoundary(request.subject.file, 41, 44).refined()

        val rejected =
            RelationFact.create(
                request,
                source = related(request.subject),
                target = subject,
                occurrence = occurrence,
                provenance = RelationProvenance.K2_AUTHORED_SOURCE,
            )

        assertEquals(
            RelationFactFailure.SUBJECT_ORIENTATION_MISMATCH,
            (rejected as Refinement.Rejected).failure,
        )
    }

    @Test
    fun `terminal incomplete page has no continuation while resumable page stays bound`() {
        val request = request(RelationMeaning.References)
        val batch =
            RelationBatch.create(
                    request,
                    emptyList(),
                    RelationByteCount.parse(0L).refined(),
                    RelationWorkCount.parse(0L).refined(),
                    RelationResultCount.parse(0).refined(),
                )
                .refined()
        val terminal =
            RelationCompilation.qualifiedTerminal(
                    batch,
                    setOf(RelationLimitation.UNRESOLVED_TARGET),
                )
                .refined()
        val state = pendingReferences(request)
        val cursor = state.providerCursor
        val resumable =
            RelationCompilation.qualifiedResumable(
                    batch,
                    setOf(RelationLimitation.RESULT_LIMIT_REACHED),
                    cursor,
                    state,
                )
                .refined()

        assertInstanceOf(RelationIncompleteCoverage.TerminalIncomplete::class.java, terminal.coverage)
        val resumableCoverage =
            assertInstanceOf(
                RelationIncompleteCoverage.Resumable::class.java,
                resumable.coverage,
            )
        assertEquals(0, terminal.coverage.knownMinimum.value)
        assertEquals(0, batch.resultCount.value)
        assertEquals(
            RelationResumeFailure.MEANING_MISMATCH,
            (RelationRequest.resume(
                    (request.subject as io.github.amichne.kast.relation.contract.RelationEndpoint.Subject).selector,
                    RelationMeaning.Callers,
                    request.budget,
                    resumableCoverage.continuation,
                ) as Refinement.Rejected)
                .failure,
        )
    }

    @Test
    fun `resumable page rejects a cursor that cannot make forward progress`() {
        val request = request(RelationMeaning.References)
        val batch =
            RelationBatch.create(
                    request,
                    emptyList(),
                    RelationByteCount.parse(0L).refined(),
                    RelationWorkCount.parse(0L).refined(),
                    RelationResultCount.parse(0).refined(),
                )
                .refined()

        val result =
            RelationCompilation.qualifiedResumable(
                batch,
                setOf(RelationLimitation.TIME_LIMIT_REACHED),
                request.providerCursor,
                pendingReferences(request),
            )

        assertEquals(
            RelationIncompleteCoverageFailure.CURSOR_NOT_ADVANCED,
            (result as Refinement.Rejected).failure,
        )
    }

    @Test
    fun `provider cursor commits order into its consumed prefix`() {
        val first = RelationProviderItemDescriptor.parse("first").refined()
        val second = RelationProviderItemDescriptor.parse("second").refined()

        val forward =
            RelationProviderCursor.start(RelationProviderKind.INTELLIJ_REFERENCES_V2).advance(first).advance(second)
        val moved =
            RelationProviderCursor.start(RelationProviderKind.INTELLIJ_REFERENCES_V2).advance(second).advance(first)

        assertEquals(2L, forward.nextPosition.value)
        org.junit.jupiter.api.Assertions.assertNotEquals(
            forward.consumedPrefixDigest,
            moved.consumedPrefixDigest,
        )
    }

    @Test
    fun `detached reference successors preserve unread input and share immutable inventories`() {
        val request = request(RelationMeaning.References)
        val file = request.subject.file
        val first =
            RelationProviderLocator.Reference(
                file,
                io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange.parse(1, 2).refined(),
                RelationProviderItemDescriptor.parse("first").refined(),
            )
        val second =
            RelationProviderLocator.Reference(
                file,
                io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange.parse(3, 4).refined(),
                RelationProviderItemDescriptor.parse("second").refined(),
            )
        val locators = mutableListOf(first, second)
        val prepared = RelationProviderState.references(locators)
        locators.clear()
        val successor = prepared.consume()

        assertEquals(listOf(first, second), prepared.prepared)
        assertEquals(listOf(second), successor.prepared)
        assertSame(second, successor.prepared.single())
        assertEquals(prepared.retainedBytes, successor.retainedBytes)
        assertNotEquals(prepared.canonicalProjection(), successor.canonicalProjection())
        assertEquals(false, successor.consume().hasUnfinishedWork)
        assertThrows(UnsupportedOperationException::class.java) {
            (prepared.prepared as MutableList).clear()
        }
    }

    @Test
    fun `a published batch owns immutable exact facts independently of the caller list`() {
        val request = request(RelationMeaning.Callees)
        val fact =
            RelationFact.create(
                    request,
                    request.subject,
                    related(request.subject),
                    RelationOccurrence.fromBoundary(request.subject.file, 41, 42).refined(),
                    RelationProvenance.K2_AUTHORED_SOURCE,
                )
                .refined()
        val input = mutableListOf(fact)
        val batch =
            RelationBatch.create(
                    request,
                    input,
                    RelationByteCount.parse(fact.canonicalProjection().toByteArray(Charsets.UTF_8).size.toLong())
                        .refined(),
                    RelationWorkCount.parse(1).refined(),
                    RelationResultCount.parse(1).refined(),
                )
                .refined()
        input.clear()
        assertEquals(listOf(fact), batch.facts)
        assertThrows(UnsupportedOperationException::class.java) {
            (batch.facts as MutableList<RelationFact>).clear()
        }
        assertSame(fact, batch.facts.single())
        assertEquals(1, batch.resultCount.value)
        assertEquals(RelationFactCoverage.EXACT_COMPILER_CONFIRMED, batch.facts.single().coverage)
    }

    private fun nativeFile(
        lease: io.github.amichne.kast.workspace.contract.SemanticReadAuthority,
        name: String,
        path: Path,
    ) =
        (SymbolDiscoveryCandidate.fromBoundary(
                    SymbolDiscoveryKind.SYMBOL,
                    name,
                    lease,
                    path,
                    "file://$path",
                    0,
                )
                .refined()
                .location as SymbolDiscoveryCandidateLocation.Declaration)
            .file

    private fun related(subject: RelationEndpoint): RelationEndpoint.Resolved =
        RelationEndpoint.resolve(
                subject.lease,
                subject.scope,
                CompilerGroundedSymbolEvidence.fromBoundary(
                        subject.file,
                        71,
                        82,
                        "related",
                        "sample.Related.run",
                        CompilerSymbolKind.FUNCTION,
                        CanonicalCompilerSignature.function(
                                "sample.Related.run",
                                null,
                                emptyList(),
                                emptyList(),
                                0,
                            )
                            .refined(),
                    )
                    .refined(),
            )
            .refined()

    private fun pendingReferences(request: RelationRequest): RelationProviderState =
        RelationProviderState.references(
            listOf(0, 1).map { ordinal ->
                RelationProviderLocator.Reference(
                    request.subject.file,
                    io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange.parse(ordinal, ordinal + 1)
                        .refined(),
                    RelationProviderItemDescriptor.parse("pending:$ordinal").refined(),
                )
            }
        )

    private fun request(meaning: RelationMeaning): RelationRequest =
        RelationRequest.start(
            selector(),
            meaning,
            RelationBudget(
                ResourceBudget(
                    ResultLimit.parse(8).refined(),
                    WorkUnitLimit.parse(32L).refined(),
                    ElapsedTimeLimitMillis.parse(1_000L).refined(),
                ),
                RelationByteLimit.parse(100_000L).refined(),
            ),
        )

    private fun selector(exactFile: Boolean = false): SymbolSelector {
        val lease =
            SemanticReadLease(
                CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined(),
                readTestGeneration(19L).refined(),
            )
        val request =
            SymbolDiscoveryRequest(
                SymbolSearchScopeRequest(
                    lease,
                    if (exactFile)
                        SymbolSearchScope.ExactFile(
                            io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath.fromCanonicalPath(
                                    lease.workspaceRoot,
                                    Path.of("/workspace/src/Subject.kt"),
                                )
                                .refined(),
                            SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                            SymbolGeneratedSourcePolicy.INCLUDE,
                        )
                    else
                        SymbolSearchScope.Workspace(
                            SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                            SymbolGeneratedSourcePolicy.INCLUDE,
                            SymbolLibraryPolicy.EXCLUDE,
                        ),
                ),
                SymbolDiscoveryTarget.Name(
                    kind = SymbolNameDiscoveryKind.SYMBOL,
                    pattern = SymbolDiscoveryPattern.parse("run").refined(),
                    match = SymbolDiscoveryMatch.FUZZY,
                    locals = SymbolLocalDeclarationPolicy.INCLUDE,
                ),
                SymbolDiscoveryBudget(
                    ResourceBudget(
                        ResultLimit.parse(1).refined(),
                        WorkUnitLimit.parse(8L).refined(),
                        ElapsedTimeLimitMillis.parse(1_000L).refined(),
                    ),
                    SymbolDiscoveryByteLimit.parse(10_000L).refined(),
                ),
            )
        val candidate =
            SymbolDiscoveryCandidate.fromBoundary(
                    SymbolDiscoveryKind.SYMBOL,
                    "run",
                    lease,
                    Path.of("/workspace/src/Subject.kt"),
                    "file:///workspace/src/Subject.kt",
                    41,
                )
                .refined()
        val batch =
            SymbolDiscoveryBatch.create(
                    request,
                    listOf(candidate),
                    SymbolDiscoveryByteCount.parse(candidate.projectedUtf8Size().value).refined(),
                    SymbolDiscoveryWorkCount.parse(1L).refined(),
                    SymbolDiscoveryTimings(
                        SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                        SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                    ),
                )
                .refined()
        val selection = SymbolDiscoverySelection.select(batch, 0).refined()
        val location = selection.candidate.location as SymbolDiscoveryCandidateLocation.Declaration
        val evidence =
            CompilerGroundedSymbolEvidence.fromBoundary(
                    location.file,
                    location.offset.value,
                    location.offset.value + 10,
                    selection.candidate.name.value,
                    "sample.Subject.run",
                    CompilerSymbolKind.FUNCTION,
                    CanonicalCompilerSignature.function(
                            "sample.Subject.run",
                            null,
                            emptyList(),
                            emptyList(),
                            0,
                        )
                        .refined(),
                )
                .refined()
        return SymbolSelector.issue(selection, evidence).refined()
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}
