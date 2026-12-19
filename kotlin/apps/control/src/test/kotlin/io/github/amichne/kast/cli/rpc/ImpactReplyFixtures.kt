package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactAccountingDocument
import io.github.amichne.kast.protocol.contract.ImpactAccountingStatusDocument
import io.github.amichne.kast.protocol.contract.ImpactAccountingViewDocument
import io.github.amichne.kast.protocol.contract.ImpactBoundaryObligationDocument
import io.github.amichne.kast.protocol.contract.ImpactClosureDocument
import io.github.amichne.kast.protocol.contract.ImpactCompilerTransferDocument
import io.github.amichne.kast.protocol.contract.ImpactContentViewDocument
import io.github.amichne.kast.protocol.contract.ImpactDeclarationReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactEvidenceRevisionDocument
import io.github.amichne.kast.protocol.contract.ImpactExcerptExtentDocument
import io.github.amichne.kast.protocol.contract.ImpactExcerptTextDocument
import io.github.amichne.kast.protocol.contract.ImpactExecutionStopDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingEvidenceReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingLastEdgeDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingRepresentationDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowObligationEvidenceDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowSemanticsDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactModelFormatDocument
import io.github.amichne.kast.protocol.contract.ImpactPathClassificationDocument
import io.github.amichne.kast.protocol.contract.ImpactPathDocument
import io.github.amichne.kast.protocol.contract.ImpactPathStepDocument
import io.github.amichne.kast.protocol.contract.ImpactPathTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactRelationshipDocument
import io.github.amichne.kast.protocol.contract.ImpactRepresentationEvidenceDocument
import io.github.amichne.kast.protocol.contract.ImpactRequestedBoundaryDocument
import io.github.amichne.kast.protocol.contract.ImpactRequiredObligationDocument
import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementFailureDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePositionDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceExcerptDocument
import io.github.amichne.kast.protocol.contract.ImpactSourcePositionDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceRangeDocument
import io.github.amichne.kast.protocol.contract.ImpactTransferKindDocument
import io.github.amichne.kast.protocol.contract.ImpactValueRoleDocument
import io.github.amichne.kast.protocol.contract.ImpactValueSiteReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessItemDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryCountDocument
import io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.wire.presentation.AgentInterfaceDiscoveryFixture

/** Production-serialized replies of a callers query, an impact run and its findings, for the impact command. */
internal object ImpactReplyFixtures {
    private const val EXCERPT_LIMIT = 80

    /** The live basis of one Host read. Each page fixture states [AgentInterfaceDiscoveryFixture.HOST] as its basis. */
    private fun live(host: String) =
        ImpactSemanticBasisDocument.Live(
            text("/workspace"),
            text(host),
            ImpactEvidenceRevisionDocument.parse(7).fixtureValue(),
            ImpactContentViewDocument.SAVED_PSI_COMMITTED,
            ImpactModelFormatDocument.parse(1).fixtureValue(),
        )

    private const val PEER_HOST = "00000000-0000-0000-0000-0000000000aa"
    private const val PEER_FILE = "/peer/Peer.kt"

    private val owner =
        ImpactDeclarationReferenceDocument(
            live(AgentInterfaceDiscoveryFixture.HOST),
            text("/workspace/File.kt"),
            ImpactSourceRangeDocument(offset(0), offset(100)),
            text("canonical-signature-sha256-v1|" + "a".repeat(64)),
        )
    private val site =
        ImpactValueSiteReferenceDocument(
            owner,
            ImpactSourceRangeDocument(offset(10), offset(11)),
            ImpactValueRoleDocument.ExpressionResult,
        )

    fun seed(start: Int) =
        QueryImpactProducerDocument(
            enclosing = text("exact:v5:e"),
            callable = text("exact:v5:c"),
            anchor = ImpactSourceRangeDocument(offset(start), offset(start + 15)),
        )

    /** A callers occurrence row, as Kast issues it for a call that produces a value or for any other call. */
    fun caller(producer: QueryOccurrenceProducerDocument): QueryResultItemDocument.Occurrence =
        RecipeCallers.occurrenceRows.first().copy(producer = producer)

    fun seeded(start: Int) = caller(QueryOccurrenceProducerDocument.Seed(seed(start)))

    fun unseeded(cause: QueryProducerSeedUnavailableDocument) =
        caller(QueryOccurrenceProducerDocument.Unavailable(cause))

    /** Every callers row on one complete page. */
    fun callers(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.complete(retained(RecipeCallers.occurrences, rows.toList()).firstRows(rows.size))

    /** The proven callers rows of one qualified page: their coverage is not proven. */
    fun qualifiedCallers(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.incomplete(retained(RecipeCallers.occurrences, rows.toList()).firstRows(rows.size))

    /** A callers query whose completion is unproven; its proven rows are retained as [recipeResult]. */
    val unprovenCallers: ToolRpcReply = RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult))

    private val run = RecipeCallers.occurrences.copy(output = QueryOutputDocument.ValuePaths)

    private val noPaths = retained(run, emptyList())

    /** A proven run with no value path, retained as [recipeResult]: its investigation is conserved. */
    val traced: ToolRpcReply =
        RecipePageFixtures.complete(
            noPaths.copy(
                impactAccounting =
                    investigated(ImpactAccountingStatusDocument.Conserved, ImpactAccountingViewDocument.Paths, 0)
            )
        )

    private fun site(start: Int, end: Int) =
        ImpactValueSiteReferenceDocument(
            owner,
            ImpactSourceRangeDocument(offset(start), offset(end)),
            ImpactValueRoleDocument.ExpressionResult,
        )

    private fun step(
        source: ImpactValueSiteReferenceDocument,
        target: ImpactValueSiteReferenceDocument,
        kind: ImpactTransferKindDocument,
    ) = ImpactPathStepDocument.Compiler(ImpactCompilerTransferDocument(source, target, kind))

    /**
     * The value of the call at 10 bound at 30, read at 40 and passed to the call at 45, which Kast cannot follow. Each
     * place has the Host's line and the start of its text.
     */
    val externalPath: ImpactPathDocument =
        ImpactPathDocument(
            producer = site(10, 25),
            steps =
                bounded(
                    step(site(10, 25), site(30, 33), ImpactTransferKindDocument.LOCAL_BINDING),
                    step(site(30, 33), site(40, 43), ImpactTransferKindDocument.LOCAL_READ),
                ),
            representation = ImpactRepresentationEvidenceDocument.NotModeled,
            terminal =
                ImpactPathTerminalDocument.UnresolvedFlow(
                    site(40, 43),
                    ImpactFlowUnsupportedDocument.EXTERNAL_CALL,
                    ImpactFlowObligationEvidenceDocument.Expression(
                        text("KtCallExpression"),
                        ImpactSourceRangeDocument(offset(29), offset(44)),
                    ),
                ),
            positions =
                bounded(
                    placed(10, 25, line(2, 1, 16), excerpt("encrypt(secret)")),
                    placed(30, 33, line(3, 5, 8), excerpt("res")),
                    placed(40, 43, line(4, 16, 19), excerpt("res")),
                    placed(29, 44, line(4, 5, 20), excerpt("assertThat(res)")),
                ),
        )

    /** A site in [PEER_FILE] that another Host read, on that Host's live basis. */
    private val peerOwner = owner.copy(basis = live(PEER_HOST), file = text(PEER_FILE))

    /**
     * The value of the call at 10 passed to a call at 50 in a file that another Host read, which Kast cannot follow.
     * The site and the expression where the flow stops are on that Host's basis.
     */
    val peerPath: ImpactPathDocument =
        ImpactPathDocument(
            producer = site(10, 25),
            steps = bounded(),
            representation = ImpactRepresentationEvidenceDocument.NotModeled,
            terminal =
                ImpactPathTerminalDocument.UnresolvedFlow(
                    ImpactValueSiteReferenceDocument(
                        peerOwner,
                        ImpactSourceRangeDocument(offset(50), offset(53)),
                        ImpactValueRoleDocument.ExpressionResult,
                    ),
                    ImpactFlowUnsupportedDocument.EXTERNAL_CALL,
                    ImpactFlowObligationEvidenceDocument.Expression(
                        text("KtCallExpression"),
                        ImpactSourceRangeDocument(offset(48), offset(54)),
                    ),
                ),
            positions =
                bounded(
                    placed(10, 25, line(2, 1, 16), excerpt("encrypt(secret)")),
                    placed(50, 53, line(5, 3, 6), excerpt("res"), PEER_FILE),
                    placed(48, 54, line(5, 1, 7), excerpt("f(res)"), PEER_FILE),
                ),
        )

    /** [externalPath] without the Host's position for the expression where it stops. */
    val unplacedStopPath: ImpactPathDocument =
        externalPath.copy(positions = bounded(*externalPath.positions.values.dropLast(1).toTypedArray()))

    /** The value of the call at 10, which takes no step before the investigation stops on a cycle. */
    val stoppedPath: ImpactPathDocument =
        ImpactPathDocument(
            producer = site(10, 25),
            steps = bounded(),
            representation = ImpactRepresentationEvidenceDocument.NotModeled,
            terminal =
                ImpactPathTerminalDocument.ExecutionStop(
                    ImpactExecutionStopDocument.Cycle(site(10, 25), bounded(), count(0), site(10, 25))
                ),
            positions =
                bounded(
                    ImpactSitePositionDocument(
                        text("/workspace/File.kt"),
                        ImpactSourceRangeDocument(offset(10), offset(25)),
                        ImpactSitePlacementDocument.Unplaced(ImpactSitePlacementFailureDocument.AUTHORITY_MOVED),
                    )
                ),
        )

    private fun line(line: Int, from: Int, to: Int) =
        ImpactSourcePositionDocument(line, from) to ImpactSourcePositionDocument(line, to)

    /** The Host's excerpt of a range on one line, under the Host's bound. */
    private fun excerpt(raw: String) =
        ImpactSourceExcerptDocument(
            ImpactExcerptTextDocument.parse(raw).fixtureValue(),
            ImpactExcerptExtentDocument.WHOLE,
            EXCERPT_LIMIT,
        )

    private fun placed(
        start: Int,
        end: Int,
        positions: Pair<ImpactSourcePositionDocument, ImpactSourcePositionDocument>,
        excerpt: ImpactSourceExcerptDocument,
        file: String = "/workspace/File.kt",
    ) =
        ImpactSitePositionDocument(
            text(file),
            ImpactSourceRangeDocument(offset(start), offset(end)),
            ImpactSitePlacementDocument.Placed(positions.first, positions.second, excerpt),
        )

    private fun pathRows(paths: Array<out ImpactPathDocument>) =
        retained(run, paths.map { QueryResultItemDocument.ValuePath(it) })

    /** A proven run whose every path is on one page, retained as [recipeResult]. */
    fun traced(vararg paths: ImpactPathDocument): ToolRpcReply =
        RecipePageFixtures.complete(
            pathRows(paths)
                .copy(
                    impactAccounting =
                        investigated(
                            ImpactAccountingStatusDocument.Conserved,
                            ImpactAccountingViewDocument.Paths,
                            paths.size,
                        )
                )
                .firstRows(paths.size)
        )

    /** The confirmed callers rows of a callers query that accepts a partial answer and whose completion is unproven. */
    fun partialCallers(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.partialAnswer(retained(RecipeCallers.occurrences, rows.toList()).firstRows(rows.size))

    /** The confirmed paths of a run that accepts a partial answer and whose completion is unproven. */
    fun partialAnswer(vararg paths: ImpactPathDocument): ToolRpcReply =
        RecipePageFixtures.partialAnswer(
            pathRows(paths)
                .copy(impactAccounting = ImpactAccountingDocument.EvidenceOnly(count(paths.size)))
                .firstRows(paths.size)
        )

    /** The proven paths of a run that is not proven complete, retained as [recipeResult]. */
    fun qualified(vararg paths: ImpactPathDocument): ToolRpcReply =
        RecipePageFixtures.incomplete(
            pathRows(paths)
                .copy(impactAccounting = ImpactAccountingDocument.EvidenceOnly(count(paths.size)))
                .firstRows(paths.size)
        )

    /** A run that is not proven complete, retained as [recipeResult]; only its own evidence accounts for it. */
    val qualified: ToolRpcReply =
        RecipePageFixtures.incomplete(noPaths.copy(impactAccounting = ImpactAccountingDocument.EvidenceOnly(count(0))))

    /** A run whose completion is unproven; its paths are retained as [recipeResult]. */
    val unproven: ToolRpcReply = RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult))

    private val findingsOutput = QueryOutputDocument.ImpactWitness(ImpactWitnessSectionDocument.FINDINGS)

    /** One qualified findings page, one finding for each terminal, in order. */
    fun findings(vararg terminals: ImpactFindingTerminalDocument): ToolRpcReply {
        val rows = terminals.mapIndexed { ordinal, terminal -> finding(ordinal, terminal) }
        val accounting =
            investigated(
                ImpactAccountingStatusDocument.SelectedSubset(
                    ImpactClosureDocument.Unresolved(bounded(ImpactRequiredObligationDocument.NATIVE_FLOW))
                ),
                ImpactAccountingViewDocument.Witness(
                    ImpactWitnessSectionDocument.FINDINGS,
                    firstOrdinal = count(0),
                    nextOrdinal = count(rows.size),
                    sectionCount = count(rows.size),
                ),
                rows.size,
            )
        val page = retained(run.copy(output = findingsOutput), rows, findingsOutput).copy(impactAccounting = accounting)
        return RecipePageFixtures.incomplete(page.firstRows(rows.size))
    }

    private fun finding(ordinal: Int, terminal: ImpactFindingTerminalDocument) =
        QueryResultItemDocument.ImpactWitness(
            ImpactWitnessItemDocument(
                ImpactWitnessSectionDocument.FINDINGS,
                count(ordinal),
                ImpactWitnessDocument.Finding(
                    ImpactFindingDocument(
                        path =
                            ImpactFindingEvidenceReferenceDocument(
                                count(ordinal),
                                QueryResultRowReference.parse(
                                        "result-row:v1:00000000-0000-0000-0000-00000000000${ordinal + 1}"
                                    )
                                    .fixtureValue(),
                            ),
                        producer = site,
                        destination = site,
                        representation = ImpactFindingRepresentationDocument.NotModeled,
                        terminal = terminal,
                        boundaryObligations =
                            BoundedProtocolList.create(emptyList<ImpactBoundaryObligationDocument>()).fixtureValue(),
                        classification = ImpactPathClassificationDocument.Established(ImpactRelationshipDocument.EXACT),
                        lastEdge = ImpactFindingLastEdgeDocument.None,
                        missing = bounded(ImpactRequiredObligationDocument.NATIVE_FLOW),
                        positions =
                            bounded(
                                ImpactSitePositionDocument(
                                    site.enclosing.file,
                                    site.range,
                                    ImpactSitePlacementDocument.Unplaced(ImpactSitePlacementFailureDocument.NOT_PLACED),
                                )
                            ),
                    )
                ),
            )
        )

    private fun investigated(status: ImpactAccountingStatusDocument, view: ImpactAccountingViewDocument, paths: Int) =
        ImpactAccountingDocument.Investigated(
            seeds = bounded(site),
            requestedDomain = ImpactRequestedBoundaryDocument.Workspace,
            semantics = ImpactFlowSemanticsDocument.KOTLIN_FORWARD_V1,
            representationModelReferences = bounded(),
            boundaryModelReferences = bounded(),
            originalReadRejectionCount = count(0),
            originalObservationCount = count(0),
            originalPathCount = count(paths),
            pagePathCount = count(if (view == ImpactAccountingViewDocument.Paths) paths else 0),
            status = status,
            view = view,
            requestedSites = bounded(),
        )

    private fun count(value: Int) = QueryDiscoveryCountDocument.parse(value.toLong()).fixtureValue()
}
