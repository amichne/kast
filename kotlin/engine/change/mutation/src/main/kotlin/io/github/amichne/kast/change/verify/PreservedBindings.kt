package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.ExpectedAddDeclarationDelta
import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy

/** The source that a binding comparison reads. A comparison never claims a reference outside its scope. */
enum class BindingComparisonScope {
    /**
     * Each production, test and generated source root of the imported workspace model. A library, a build script
     * outside a source root and a source root that the model does not hold are outside this scope.
     */
    WORKSPACE_SOURCES;

    /** The one-hop read boundary that covers this scope. */
    val boundary: RelationSearchBoundary
        get() =
            when (this) {
                WORKSPACE_SOURCES -> RelationSearchBoundary.WORKSPACE_SOURCES
            }

    /** The search scope that a selector must carry so that the read covers this scope and no narrower one. */
    val search: SymbolSearchScope
        get() =
            when (this) {
                WORKSPACE_SOURCES ->
                    SymbolSearchScope.Workspace(
                        SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                        SymbolGeneratedSourcePolicy.INCLUDE,
                        SymbolLibraryPolicy.EXCLUDE,
                    )
            }
}

/**
 * Each declaration whose name the added text makes visible without a qualifier in code that existed before the edit.
 *
 * [added] is the declaration of the plan. [companionMembers] are the direct members of an added companion object: the
 * body of the class that holds the companion sees them without a qualifier. No other nested declaration is visible
 * outside the added text without a qualifier that names the added declaration.
 */
class IntroducedDeclarations(
    val added: SymbolSelector,
    companionMembers: List<SymbolSelector>,
    val inheritedNames: InheritedCompanionNames,
) {
    /** A declaration that brings no inherited name into the class body. */
    constructor(
        added: SymbolSelector,
        companionMembers: List<SymbolSelector>,
    ) : this(added, companionMembers, InheritedCompanionNames.NONE)

    val companionMembers: List<SymbolSelector> = companionMembers.toList()
    val all: List<SymbolSelector> = listOf(added) + this.companionMembers
}

/**
 * The names that an added companion object inherits. The body of the class that holds the companion sees them without a
 * qualifier, as it sees the direct members.
 */
enum class InheritedCompanionNames {
    /** The added declaration is not a companion object, or the companion object names no supertype. */
    NONE,

    /**
     * The added companion object names a supertype. Its inherited members are declared outside the added text, and no
     * read of the comparison lists the references that they capture.
     */
    UNLISTED,
}

enum class BindingComparisonFailure {
    /**
     * A read is absent, rejected or not complete, or the edit introduces a name that no read lists. An incomplete read
     * cannot show that no reference changed.
     */
    SCOPE_NOT_COVERED,

    /** A read has another subject, meaning, authority or boundary than the comparison requires. */
    READ_MISMATCH,

    /** A reference outside the added text resolves to an introduced declaration. */
    EXISTING_REFERENCE_CAPTURED,
}

/**
 * Proof that no reference that existed before the edit resolves to a declaration that the edit introduced.
 *
 * Before the write no introduced declaration exists, so no reference resolves to one. After the write, one complete
 * `References` read of each introduced declaration lists every reference in [scope] that resolves to it. Each listed
 * reference lies inside the added text. Thus each reference outside the added text resolves to a declaration that
 * existed before the write.
 *
 * The proof does not cover a reference outside [scope]. It does not show that a reference keeps its target when a
 * compiler error replaces the resolution; the diagnostic obligation of the plan covers the edited file only.
 */
class PreservedBindings
private constructor(
    val scope: BindingComparisonScope,
    val introduced: List<CompilerGroundedSymbolEvidence>,
    val referencesInsideAddedText: Int,
) {
    companion object {
        /**
         * The one read that the comparison accepts for [declaration]: each reference to it in the scope of the
         * comparison, from the start, under [budget]. A read that ends before the scope is covered is not complete.
         */
        fun request(declaration: SymbolSelector, budget: RelationBudget): RelationRequest =
            RelationRequest.start(
                selector = declaration,
                meaning = RelationMeaning.References,
                budget = budget,
                boundary = BindingComparisonScope.WORKSPACE_SOURCES.boundary,
            )

        /** The comparison for the one declaration that [plan] adds to its target file. */
        fun compare(
            plan: LiveAddDeclarationChangePlan,
            introduced: IntroducedDeclarations,
            reads: List<RelationReadResult>,
        ): Refinement<PreservedBindings, BindingComparisonFailure> =
            compare(plan.target.file, plan.expectedSemanticDelta, introduced, reads)

        /**
         * Proof transition: `(SymbolDiscoveryFileIdentity, ExpectedAddDeclarationDelta, IntroducedDeclarations,
         * List<RelationReadResult>) -> Refinement<PreservedBindings, BindingComparisonFailure>`.
         *
         * Establishes one complete read for each introduced declaration, bound to [file] and to the [expected]
         * declaration, with no reference outside the added text. [BindingComparisonFailure] is the closed expected
         * failure. No other producer of [PreservedBindings] exists. A write set of several files makes one comparison
         * for each declaration that it adds.
         */
        fun compare(
            file: SymbolDiscoveryFileIdentity,
            expected: ExpectedAddDeclarationDelta,
            introduced: IntroducedDeclarations,
            reads: List<RelationReadResult>,
        ): Refinement<PreservedBindings, BindingComparisonFailure> {
            val scope = BindingComparisonScope.WORKSPACE_SOURCES
            if (!introduced.matches(file, expected, scope))
                return Refinement.Rejected(BindingComparisonFailure.READ_MISMATCH)
            val listed =
                when (introduced.inheritedNames) {
                    InheritedCompanionNames.NONE -> reads.size == introduced.all.size
                    InheritedCompanionNames.UNLISTED -> false
                }
            if (!listed) return Refinement.Rejected(BindingComparisonFailure.SCOPE_NOT_COVERED)
            val added = CompilerGroundedSymbolEvidence.fromSelector(introduced.added)
            val counted =
                introduced.all
                    .zip(reads)
                    .map { (declaration, read) -> referencesInside(scope, added, declaration, read) }
                    .fold<_, Refinement<Int, BindingComparisonFailure>>(Refinement.Refined(0)) { total, next ->
                        when (total) {
                            is Refinement.Rejected -> total
                            is Refinement.Refined ->
                                when (next) {
                                    is Refinement.Rejected -> next
                                    is Refinement.Refined -> Refinement.Refined(total.value + next.value)
                                }
                        }
                    }
            val inside =
                when (counted) {
                    is Refinement.Refined -> counted.value
                    is Refinement.Rejected -> return counted
                }
            return Refinement.Refined(
                PreservedBindings(
                    scope = scope,
                    introduced = introduced.all.map(CompilerGroundedSymbolEvidence::fromSelector),
                    referencesInsideAddedText = inside,
                )
            )
        }
    }
}

private fun IntroducedDeclarations.matches(
    file: SymbolDiscoveryFileIdentity,
    expected: ExpectedAddDeclarationDelta,
    scope: BindingComparisonScope,
): Boolean {
    if (
        added.file != file ||
            added.name.value != expected.declarationName ||
            added.kind != expected.declarationKind.compilerKind()
    ) {
        return false
    }
    if (all.any { it.lease != added.lease || it.file != added.file }) return false
    if (all.any { it.scope != scope.search || it.constraints != SymbolDiscoveryConstraints.None }) return false
    return companionMembers.all { member ->
        added.range.startInclusive <= member.range.startInclusive &&
            member.range.endExclusive <= added.range.endExclusive
    }
}

private fun referencesInside(
    scope: BindingComparisonScope,
    added: CompilerGroundedSymbolEvidence,
    declaration: SymbolSelector,
    read: RelationReadResult,
): Refinement<Int, BindingComparisonFailure> {
    val complete =
        when (read) {
            is RelationReadResult.Complete -> read
            is RelationReadResult.Qualified,
            is RelationReadResult.Rejected,
            is RelationReadResult.SourceRootsNotImported ->
                return Refinement.Rejected(BindingComparisonFailure.SCOPE_NOT_COVERED)
        }
    val request = complete.batch.request
    if (!request.readsFromStart(scope) || !request.reads(declaration)) {
        return Refinement.Rejected(BindingComparisonFailure.READ_MISMATCH)
    }
    if (complete.batch.omissions.isNotEmpty()) return Refinement.Rejected(BindingComparisonFailure.SCOPE_NOT_COVERED)
    val occurrences =
        (complete.batch.facts.map { it.occurrence } + complete.batch.referenceOccurrences.map { it.occurrence })
            .distinct()
    if (occurrences.any { !added.holds(it) }) {
        return Refinement.Rejected(BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED)
    }
    return Refinement.Refined(occurrences.size)
}

private fun RelationRequest.readsFromStart(scope: BindingComparisonScope): Boolean =
    meaning == RelationMeaning.References && position == RelationReadPosition.Start && boundary == scope.boundary

private fun RelationRequest.reads(declaration: SymbolSelector): Boolean =
    subject.lease == declaration.lease && subject.fingerprint == RelationEndpoint.subject(declaration).fingerprint

private fun CompilerGroundedSymbolEvidence.holds(occurrence: RelationOccurrence): Boolean =
    occurrence.file == file &&
        range.startInclusive <= occurrence.range.startInclusive &&
        occurrence.range.endExclusive <= range.endExclusive

private fun AddDeclarationKind.compilerKind(): CompilerSymbolKind =
    when (this) {
        AddDeclarationKind.CLASS,
        AddDeclarationKind.INTERFACE,
        AddDeclarationKind.OBJECT,
        AddDeclarationKind.ENUM_CLASS,
        AddDeclarationKind.ANNOTATION_CLASS -> CompilerSymbolKind.CLASSLIKE
        AddDeclarationKind.FUNCTION -> CompilerSymbolKind.FUNCTION
        AddDeclarationKind.PROPERTY -> CompilerSymbolKind.PROPERTY
        AddDeclarationKind.TYPE_ALIAS -> CompilerSymbolKind.TYPE_ALIAS
    }
