package io.github.amichne.kast.change.protocol.replacement

import io.github.amichne.kast.change.contract.replacement.BoundCallReplacement
import io.github.amichne.kast.change.contract.replacement.CallReplacementCompiler
import io.github.amichne.kast.change.contract.replacement.CallReplacementCompilerFailure
import io.github.amichne.kast.change.contract.replacement.CallReplacementPlan
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipe
import io.github.amichne.kast.change.contract.replacement.SelectedDeclaration
import io.github.amichne.kast.change.contract.replacement.SelectedRecipe
import io.github.amichne.kast.change.contract.replacement.SignatureReadFailure
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallReplacementPlanQualification
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementReadFailureDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.contract.SemanticReadValidationPort
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** Finds what a request names in the source of the workspace. */
interface CallReplacementLookup {
    /** The one declaration that has [key]. */
    suspend fun declaration(key: DeclarationKey.Source): Refinement<SymbolSelector, CallReplacementPlanRejection>

    /** The occurrence that Kast issued as [call] in this snapshot. After a change of the source it names nothing. */
    fun occurrence(call: ProtocolText): Refinement<RelationOccurrence, CallReplacementPlanRejection>
}

/** The reads of one snapshot that a dry run needs. */
class CallReplacementReads(
    val lookup: CallReplacementLookup,
    val relations: RelationOperations,
    val budget: RelationBudget,
    val compiler: CallReplacementCompiler,
    val validation: SemanticReadValidationPort,
)

/**
 * Plans one call replacement over each use of the old function in the workspace, and writes nothing.
 *
 * The order of the steps is part of the contract: a recipe that no source can satisfy, a declaration that a recipe
 * cannot name, and a selection without proof of completeness each stop the run before any use has a plan.
 */
class CanonicalCallReplacementProtocol(private val reads: CallReplacementReads) {
    suspend fun execute(
        request: CallReplacementPlanRequest,
        authority: SemanticReadAuthority,
        basis: EvidenceBasis,
    ): OperationOutcome<CallReplacementPlanResult, CallReplacementPlanQualification, CallReplacementPlanRejection> =
        when (val plan = plan(request, authority)) {
            is Refinement.Refined ->
                OperationOutcome.Complete(
                    EvidenceEnvelope(CanonicalOperation.CALL_REPLACEMENT_PLAN.id, basis, plan.value)
                )
            is Refinement.Rejected -> OperationOutcome.Rejected(plan.failure)
        }

    private suspend fun plan(
        request: CallReplacementPlanRequest,
        authority: SemanticReadAuthority,
    ): Refinement<CallReplacementPlanResult, CallReplacementPlanRejection> {
        val recipe =
            when (val admitted = request.recipe.recipe()) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return Refinement.Rejected(admitted.failure.rejection())
            }
        val selected =
            when (val declarations = select(recipe)) {
                is Refinement.Refined -> declarations.value
                is Refinement.Rejected -> return declarations
            }
        val replacement =
            when (val bound = bind(recipe, selected)) {
                is Refinement.Refined -> bound.value
                is Refinement.Rejected -> return bound
            }
        val selection =
            when (val uses = selection(selected.old.selector)) {
                is Refinement.Refined -> uses.value
                is Refinement.Rejected -> return uses
            }
        val waivers =
            when (val waived = waivers(request, selection)) {
                is Refinement.Refined -> waived.value
                is Refinement.Rejected -> return waived
            }
        val references =
            when (
                val planned =
                    reads.compiler.plan(
                        replacement = replacement,
                        recipe = selected,
                        selection = selection,
                        waived = waivers.keys,
                    )
            ) {
                is Refinement.Refined -> planned.value
                is Refinement.Rejected -> return Refinement.Rejected(planned.failure.rejection())
            }
        return if (reads.validation.validate(authority) != SemanticReadValidation.CURRENT)
            readRejected(CallReplacementReadFailureDocument.WORKSPACE_CHANGED)
        else Refinement.Refined(CallReplacementPlan.partition(selection, references).admitted().document(waivers))
    }

    private suspend fun select(
        recipe: CallReplacementRecipe
    ): Refinement<SelectedRecipe, CallReplacementPlanRejection> {
        val selected = mutableListOf<SelectedDeclaration>()
        for (key in listOf(recipe.old, recipe.new) + recipe.constructors) {
            when (val declaration = reads.lookup.declaration(key)) {
                is Refinement.Refined -> selected += SelectedDeclaration(key, declaration.value)
                is Refinement.Rejected -> return declaration
            }
        }
        return Refinement.Refined(SelectedRecipe(selected[0], selected[1], selected.drop(2)))
    }

    private fun bind(
        recipe: CallReplacementRecipe,
        selected: SelectedRecipe,
    ): Refinement<BoundCallReplacement, CallReplacementPlanRejection> {
        val signatures =
            when (val read = reads.compiler.signatures(selected)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return Refinement.Rejected(read.failure.rejection())
            }
        return when (val bound = BoundCallReplacement.bind(recipe, signatures)) {
            is Refinement.Refined -> bound
            is Refinement.Rejected -> Refinement.Rejected(bound.failure.rejection())
        }
    }

    /** The terms for each waived call. A call that [selection] does not hold comes from another source. */
    private fun waivers(
        request: CallReplacementPlanRequest,
        selection: Set<RelationOccurrence>,
    ): Refinement<Map<RelationOccurrence, RuleWaiverTerms>, CallReplacementPlanRejection> {
        val waivers = mutableMapOf<RelationOccurrence, RuleWaiverTerms>()
        for (waived in request.waived.values) {
            when (val call = reads.lookup.occurrence(waived.call)) {
                is Refinement.Refined -> waivers[call.value] = waived.waiver
                is Refinement.Rejected -> return call
            }
        }
        return if (selection.containsAll(waivers.keys)) Refinement.Refined(waivers)
        else readRejected(CallReplacementReadFailureDocument.WORKSPACE_CHANGED)
    }

    /**
     * Each reference to [old] in the source of the workspace. The scope names generated source, because the declaration
     * comes from a search of authored source and its own scope would hide each generated use without a word.
     */
    private suspend fun selection(
        old: SymbolSelector
    ): Refinement<Set<RelationOccurrence>, CallReplacementPlanRejection> {
        val request =
            RelationRequest.start(
                selector = old,
                meaning = RelationMeaning.References,
                budget = reads.budget,
                boundary = RelationSearchBoundary.Explicit(EvidenceSources.WORKSPACE.scope),
            )
        return when (val read = reads.relations.read(request)) {
            is RelationReadResult.Complete -> read.batch.occurrences()
            is RelationReadResult.Qualified -> incomplete(read.coverage.limitations, read.batch.omissions)
            is RelationReadResult.SourceRootsNotImported ->
                Refinement.Rejected(CallReplacementPlanRejection.SourceRootsNotImported(read.roots.document()))
            is RelationReadResult.Rejected -> readRejected(CallReplacementReadFailureDocument.SEARCH_REJECTED)
        }
    }
}

private fun RelationBatch.occurrences(): Refinement<Set<RelationOccurrence>, CallReplacementPlanRejection> {
    val occurrences = (referenceOccurrences.map { it.occurrence } + facts.map { it.occurrence }).toSet()
    return when {
        omissions.isNotEmpty() -> incomplete(omissions.map { it.reason }.toSet(), omissions)
        occurrences.size > MAX_PROTOCOL_ITEMS -> incomplete(setOf(RelationLimitation.RESULT_LIMIT_REACHED), omissions)
        else -> Refinement.Refined(occurrences)
    }
}

private fun incomplete(limitations: Set<RelationLimitation>, omissions: List<RelationOmissionEvidence>) =
    Refinement.Rejected(
        CallReplacementPlanRejection.SelectionIncomplete(
            limitations.sorted().map<RelationLimitation, RelationLimitationDocument> { it.document() }.bounded(),
            omissions.samples(),
        )
    )

private fun readRejected(reason: CallReplacementReadFailureDocument) =
    Refinement.Rejected(CallReplacementPlanRejection.Read(reason))

private fun UnimportedSourceRoots.document(): QueryUnimportedSourceRootsDocument =
    QueryUnimportedSourceRootsDocument.of(workspaceRoot.value, roots.map { it.workspaceRelativeRoot.value }).admitted()

private fun SignatureReadFailure.rejection(): CallReplacementPlanRejection =
    when (this) {
        is SignatureReadFailure.Unsupported ->
            CallReplacementPlanRejection.DeclarationUnsupported(
                DeclarationKeyDocument.from(declaration),
                shape.document(),
            )
        is SignatureReadFailure.Unavailable -> failure.rejection()
    }

private fun CallReplacementCompilerFailure.rejection(): CallReplacementPlanRejection =
    CallReplacementPlanRejection.Read(
        when (this) {
            CallReplacementCompilerFailure.PROJECT_UNAVAILABLE -> CallReplacementReadFailureDocument.PROJECT_UNAVAILABLE
            CallReplacementCompilerFailure.SOURCE_CHANGED -> CallReplacementReadFailureDocument.WORKSPACE_CHANGED
            CallReplacementCompilerFailure.COMPILER_UNAVAILABLE ->
                CallReplacementReadFailureDocument.COMPILER_UNAVAILABLE
        }
    )
