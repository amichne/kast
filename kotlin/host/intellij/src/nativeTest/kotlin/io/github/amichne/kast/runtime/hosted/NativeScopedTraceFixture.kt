package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import io.github.amichne.kast.change.intellij.replacement.bindCallReplacementCompiler
import io.github.amichne.kast.change.protocol.replacement.CallReplacementReads
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.query.contract.QueryBranchObservation
import io.github.amichne.kast.query.protocol.CandidateSelectorTokenIssuance
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.CanonicalQueryReferences
import io.github.amichne.kast.query.protocol.CanonicalSelectorDecoding
import io.github.amichne.kast.query.protocol.CanonicalSourceReadProtocol
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.query.protocol.QueryReferenceAuthority
import io.github.amichne.kast.query.protocol.ReacquiringQueryReferences
import io.github.amichne.kast.query.protocol.decodingFailure
import io.github.amichne.kast.query.service.QueryNanoClock
import io.github.amichne.kast.query.service.QueryService
import io.github.amichne.kast.relation.contract.CallbackSummaryCachePreparationPort
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.intellij.ProjectBoundIntellijRelationPort
import io.github.amichne.kast.relation.service.RelationService
import io.github.amichne.kast.runtime.hosted.replacement.QueriedCallReplacementLookup
import io.github.amichne.kast.runtime.hosted.replacement.RecipeDeclarationQueries
import io.github.amichne.kast.source.contract.SourceReadContext
import io.github.amichne.kast.source.contract.SourceReadContextPort
import io.github.amichne.kast.source.contract.SourceReadContinuationPort
import io.github.amichne.kast.source.contract.SourceReadRejection
import io.github.amichne.kast.source.intellij.ProjectBoundIntellijSourceReadPort
import io.github.amichne.kast.source.service.SourceReadService
import io.github.amichne.kast.symbol.contract.ExactRevalidationPolicy
import io.github.amichne.kast.symbol.contract.ExactRevalidationResult
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.intellij.IntellijExactRevalidationCapture
import io.github.amichne.kast.symbol.intellij.ProjectBoundExactRevalidationPort
import io.github.amichne.kast.symbol.intellij.ProjectBoundIntellijSymbolPorts
import io.github.amichne.kast.symbol.intellij.ProjectBoundSourceRootCoverage
import io.github.amichne.kast.symbol.service.DeclarationFactsService
import io.github.amichne.kast.symbol.service.ExactRevalidationService
import io.github.amichne.kast.symbol.service.SymbolDiscoveryService
import io.github.amichne.kast.symbol.service.SymbolExactService
import io.github.amichne.kast.traversal.contract.TraversalBudget
import io.github.amichne.kast.traversal.contract.TraversalByteLimit
import io.github.amichne.kast.traversal.contract.TraversalDepthLimit
import io.github.amichne.kast.traversal.contract.TraversalFrontierLimit
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.contract.SemanticReadValidationPort
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import io.github.amichne.kast.workspace.intellij.read.IntellijReadUnexpectedFailure
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale

/** Native files and an authored imported-model observation own this compiler fixture's published basis. */
internal class NativeScopedTraceFixture(
    private val project: Project,
    root: CanonicalWorkspaceRoot,
    private val model: WorkspaceSearchScopeModel,
    private val files: List<VirtualFile>,
    /** The owned roots the IDE model holds as code roots; the rest were created after the import. */
    importedRoots: Set<Path> = model.sourceRoots.map { Path.of(it.sourceRoot.value) }.toSet(),
    vacantRoots: List<ModelOwnedSourceRoot> = emptyList(),
) {
    val lease = SemanticReadLease(root, readTestGeneration(1L).traceRefined())
    private val stamps = files.map { it.modificationStamp }
    private val sourceState =
        WorkspaceStateIdentity.parse(
                MessageDigest.getInstance("SHA-256")
                    .digest(files.flatMap { it.contentsToByteArray().asIterable() }.toByteArray())
                    .joinToString("") { "%02x".format(Locale.ROOT, it) }
            )
            .traceRefined()
    val observation = NativeTraceCounters()

    private fun current() =
        ReadAction.compute<Boolean, RuntimeException> {
            !project.isDisposed && files.map { it.modificationStamp } == stamps
        }

    private fun validation(authority: SemanticReadAuthority) = SemanticReadValidationPort { expected ->
        when {
            expected.workspaceRoot != authority.workspaceRoot -> SemanticReadValidation.ROOT_MISMATCH
            expected != authority || !current() -> SemanticReadValidation.MOVED
            else -> SemanticReadValidation.CURRENT
        }
    }

    private val importedOwners = model.sourceRoots.filter { importedRoots.contains(Path.of(it.sourceRoot.value)) }
    private val admission = IntellijSemanticSourceFileAdmission { path, sourceSets, _ ->
        importedOwners.any { owner ->
            path.startsWith(Path.of(owner.sourceRoot.value)) &&
                when (sourceSets) {
                    SymbolDiscoverySourceSets.All -> true
                    is SymbolDiscoverySourceSets.Exact -> owner.sourceSet in sourceSets.values
                }
        }
    }
    private val limits = ReadLimits.Default
    private val sourceRoots =
        ProjectBoundSourceRootCoverage(
            model = model,
            vacantRoots = vacantRoots,
            fileAdmission = admission,
            observation = observation,
        )
    private val references = CanonicalQueryReferences(model)

    fun sourceProtocol() = CanonicalSourceReadProtocol(source(), references)

    /** The reference that a row of this snapshot has for the text [name] at the first place of [place] in [file]. */
    fun issuedOccurrence(file: String, place: String, name: String): ProtocolText {
        val source = files.single { it.path.endsWith("/$file") }
        val text = String(source.contentsToByteArray(), Charsets.UTF_8)
        val start = text.indexOf(name, text.indexOf(place))
        val issued =
            references.issueRangeCandidate(
                lease = lease,
                file =
                    SymbolDiscoveryFileIdentity.fromBoundary(lease.workspaceRoot, Path.of(source.path), source.url)
                        .traceRefined(),
                rawStartInclusive = start,
                rawEndExclusive = start + name.length,
            )
        return when (issued) {
            is CandidateSelectorTokenIssuance.Issued -> issued.selector
            is CandidateSelectorTokenIssuance.Rejected -> error("No reference: ${issued.failure}")
        }
    }

    /**
     * The read `kast declared-effects check` gives each rule: this fixture's lease and model with its one-hop budget.
     */
    fun declaredEffectsCheckRead() =
        io.github.amichne.kast.relation.intellij.CallbackEffectRuleCheckRead(
            authority = lease,
            model = model,
            budget = RelationBudget(resources, RelationByteLimit.parse(RETURNED_BYTES).traceRefined()),
            limits = limits,
        )

    /** The reads that the Host gives a call replacement plan, on this fixture's lease and model. */
    fun callReplacementReads(policy: QueryInvocationPolicy): CallReplacementReads =
        CallReplacementReads(
            lookup =
                QueriedCallReplacementLookup(
                    protocol = protocol(),
                    references = references,
                    authority = lease,
                    queries =
                        RecipeDeclarationQueries(
                            NativePacketQueryServices.budget,
                            policy,
                            QueryExecutionModeDocument.BOUNDED,
                        ),
                ),
            relations = relations(),
            budget = RelationBudget(resources, RelationByteLimit.parse(RETURNED_BYTES).traceRefined()),
            compiler = bindCallReplacementCompiler(project, model),
            validation = validation(lease),
        )

    fun valueServices() =
        NativePacketQueryServices(project = project, root = lease.workspaceRoot, model = model, files = files)

    fun protocol(
        branchObservation: QueryBranchObservation = QueryBranchObservation.None,
        effects: DeclaredCallbackEffects = DeclaredCallbackEffects.None,
        summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
    ): CanonicalQueryProtocol =
        protocol(
            authority = lease,
            references = references,
            capture = null,
            branchObservation = branchObservation,
            callbacks = NativeCallbackInputs(effects, summaries),
        )

    /** The Host's project fact store, prepared for this fixture's model, so successive runs share its facts. */
    fun hostedSummaries(authority: LiveSemanticReadAuthority): CallbackSummaryCachePreparationPort {
        val store =
            (project.getService(HostedSemanticCallbackFacts::class.java).selectStore(limits) as Refinement.Refined)
                .value
        return HostedCallbackFactPreparation(project, authority, model, limits, observation, store)
    }

    fun reacquiringProtocol(
        authority: LiveSemanticReadAuthority,
        records: ExactRevalidationRecords,
    ): CanonicalQueryProtocol {
        val read =
            NativeScopedTraceFixture(project = project, root = authority.workspaceRoot, model = model, files = files)
        return read.liveProtocol(authority, records)
    }

    private fun liveProtocol(
        authority: LiveSemanticReadAuthority,
        records: ExactRevalidationRecords,
    ): CanonicalQueryProtocol {
        val capture = IntellijExactRevalidationCapture(model, observation)
        val strict =
            CanonicalQueryReferences(
                model,
                exactIssued = { selector, token, canonical ->
                    records.retain(token, canonical, capture.locator(selector).traceRefined()).traceRefined()
                },
            )
        fun service(policy: ExactRevalidationPolicy): ExactRevalidationService {
            val port =
                ProjectBoundExactRevalidationPort(
                    project = project,
                    model = model,
                    files = admission,
                    capture = capture,
                    observation = observation,
                    policy = policy,
                )
            return ExactRevalidationService(validation(authority), port, policy)
        }
        val references =
            ReacquiringQueryReferences(
                strict = strict,
                reacquisition = { token, current, policy ->
                    val locator = records.locate(token).traceRefined()
                    when (val result = service(policy).revalidate(locator, current)) {
                        is ExactRevalidationResult.Reacquired -> CanonicalSelectorDecoding.Decoded(result.selector)
                        is ExactRevalidationResult.Rejected ->
                            CanonicalSelectorDecoding.Rejected(result.reason.decodingFailure())
                    }
                },
            )
        return protocol(authority, references, capture)
    }

    private fun protocol(
        authority: SemanticReadAuthority,
        references: QueryReferenceAuthority,
        capture: IntellijExactRevalidationCapture?,
        branchObservation: QueryBranchObservation = QueryBranchObservation.None,
        callbacks: NativeCallbackInputs = NativeCallbackInputs(),
    ): CanonicalQueryProtocol {
        val validation = validation(authority)
        val symbols =
            ProjectBoundIntellijSymbolPorts.create(
                project = project,
                authority = authority,
                model = model,
                fileAdmission = admission,
                sourceRoots = sourceRoots,
                observation = observation,
                limits = limits,
                capture = capture,
            )
        val relations = relations(authority, callbacks)
        return CanonicalQueryProtocol(
            QueryService(
                discovery = SymbolDiscoveryService(validation, symbols.discovery),
                exact = SymbolExactService(validation, symbols.exact),
                source = source(authority),
                relations = relations,
                traversal = hostedTraversalOperations(relations, observation),
                traversalCeiling = traversalBudget,
                clock = QueryNanoClock(System::nanoTime),
                branchObservation = branchObservation,
                facts = DeclarationFactsService(validation, symbols.facts),
            ),
            references,
        )
    }

    /** The one-hop relation reads of this fixture's lease, as a verification read gives them to a replay. */
    fun relations(): RelationService = relations(lease, NativeCallbackInputs())

    private fun relations(authority: SemanticReadAuthority, callbacks: NativeCallbackInputs) =
        RelationService(
            validation(authority),
            ProjectBoundIntellijRelationPort.create(
                project = project,
                authority = authority,
                model = model,
                fileAdmission = admission,
                observation = observation,
                limits = limits,
                summaries = callbacks.summaries,
                effects = callbacks.effects,
            ),
            sourceRoots,
        )

    private fun source(authority: SemanticReadAuthority = lease) =
        SourceReadService(
            SourceReadContextPort { expected ->
                if (expected != authority || !current()) Refinement.Rejected(SourceReadRejection.SOURCE_STATE_MISMATCH)
                else
                    Refinement.Refined(
                        when (authority) {
                            is LiveSemanticReadAuthority -> SourceReadContext.Live(authority)
                            is SemanticReadLease -> SourceReadContext(authority, sourceState)
                        }
                    )
            },
            ProjectBoundIntellijSourceReadPort.create(
                project = project,
                authority = authority,
                model = model,
                fileAdmission = admission,
                continuations = SourceReadContinuationPort.Cursorless,
                limits = limits,
                observation = observation,
            ),
        )

    private val traversalBudget =
        TraversalBudget(
            records = resources.resultLimit,
            returnedBytes = TraversalByteLimit.parse(RETURNED_BYTES).traceRefined(),
            workUnits = resources.workUnitLimit,
            elapsedTime = resources.elapsedTimeLimit,
            depth = TraversalDepthLimit.parse(limits[ReadLimitParameter.TRAVERSAL_DEPTH].value).traceRefined(),
            frontier = TraversalFrontierLimit.parse(limits[ReadLimitParameter.TRAVERSAL_FRONTIER].value).traceRefined(),
            oneHop = RelationBudget(resources, RelationByteLimit.parse(RETURNED_BYTES).traceRefined()),
        )

    companion object {
        const val RETURNED_BYTES = 524_288L
        val resources =
            ResourceBudget(
                ResultLimit.parse(100).traceRefined(),
                WorkUnitLimit.parse(100_000L).traceRefined(),
                ElapsedTimeLimitMillis.parse(15_000L).traceRefined(),
            )
        const val SOURCE_DIRECTORY = "src/backend-service-clients"
        const val cacheText = "package scoped\nclass CacheManager {\n    fun operation() {}\n    fun execute() {}\n}\n"
        const val clientText =
            "package scoped\nfun client() { kotlin.with(CacheManager()) { operation() } }\nfun entry() { client() }\n"
        const val outsideText = "package unrelated\nfun outside() { scoped.CacheManager().operation() }\n"
    }
}

internal class NativeTraceCounters : IntellijReadObservation {
    private val counts = mutableMapOf<IntellijReadCounter, Long>()
    val terminations = mutableListOf<IntellijReadTermination>()
    val unexpectedFailures = mutableListOf<IntellijReadUnexpectedFailure>()

    override fun unexpected(failure: IntellijReadUnexpectedFailure) {
        unexpectedFailures += failure
    }

    override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
        counts[counter] = (counts[counter] ?: 0L) + amount
    }

    override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) {
        terminations += reason
    }

    operator fun get(counter: IntellijReadCounter): Long = counts[counter] ?: 0L

    fun snapshot(): Map<IntellijReadCounter, Long> = counts.toMap()
}

internal fun <Value, Failure> Refinement<Value, Failure>.traceRefined(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Invalid native TRACE fixture: $failure")
    }

/** The declared effect rules a run applies and the project fact store it shares; both default to none. */
internal data class NativeCallbackInputs(
    val effects: DeclaredCallbackEffects = DeclaredCallbackEffects.None,
    val summaries: CallbackSummaryCachePreparationPort = CallbackSummaryCachePreparationPort.Disabled,
)
