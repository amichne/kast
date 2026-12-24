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
import io.github.amichne.kast.relation.contract.RelationReferenceContext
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
 * What an add-declaration edit brings into code that existed before it.
 *
 * [added] is the declaration of the plan. Code outside the added text can resolve to it. [receiver] says whether the
 * edit also changes how that code resolves a name to a declaration that the edit did not add. [aliasUses] says whether
 * the reference read lists each use of the added name.
 */
class IntroducedDeclarations(
    val added: SymbolSelector,
    val receiver: AddedImplicitReceiver,
    val aliasUses: AddedAliasUses,
) {
    val all: List<SymbolSelector> = listOf(added)
}

/** The implicit receiver that an added declaration gives to code outside the added text. */
enum class AddedImplicitReceiver {
    /** The added declaration is not a companion object. Code outside the added text gets no new implicit receiver. */
    NONE,

    /**
     * The added declaration is a companion object. The class that holds it then resolves a name without a qualifier
     * also against the companion: its declared and inherited members, and each extension that applies to it. Most of
     * these are declared outside the added text, so a call can move to a declaration that the edit did not add. No read
     * of the added declaration lists such a call.
     */
    COMPANION_OBJECT,
}

/** Whether the reference read of an added declaration lists each use of its name. */
enum class AddedAliasUses {
    /**
     * The added declaration is not a type alias, or it is an alias of a function type or of a nullable type. Such an
     * alias has no constructor and is no value, so each use of it is a type reference, which the read lists.
     */
    LISTED,

    /**
     * The added declaration is an alias of another type. A constructor call through the alias has the class as its
     * reference target, and the reference read of the alias does not list it.
     */
    CONSTRUCTION_UNLISTED,
}

enum class BindingComparisonFailure {
    /** A read is absent, rejected or not complete. An incomplete read cannot show that no reference changed. */
    SCOPE_NOT_COVERED,

    /** A read has another subject, meaning, authority or boundary than the comparison requires. */
    READ_MISMATCH,

    /** A reference outside the added text resolves to an introduced declaration. */
    EXISTING_REFERENCE_CAPTURED,

    /**
     * The edit can change an existing reference in a way that no read of the added declaration lists: it adds an
     * implicit receiver, or a name with uses that the read does not list. No read can give the proof.
     */
    EDIT_NOT_COMPARABLE,
}

/**
 * Proof that no reference that existed before the edit resolves to the declaration that the edit added, in [scope].
 *
 * Before the write the added declaration does not exist, so no reference resolves to it. After the write, the complete
 * read of [PreservedBindings.request] lists every reference in [scope] that resolves to it. Each listed reference lies
 * inside the added text, or is an import directive. Thus each use outside the added text resolves to a declaration that
 * existed before the write.
 *
 * The proof exists only for an edit that gives existing code no new implicit receiver, and whose added name has no use
 * that the read does not list. With that, an edit can move a use from one earlier declaration to another only through
 * the added declaration.
 *
 * The proof does not cover a reference outside [scope].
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
         * Establishes the complete read of [request] for the added declaration, bound to [file] and to the [expected]
         * declaration, with no use outside the added text, no new implicit receiver and no unlisted use.
         * [BindingComparisonFailure] is the closed expected failure. No other producer of [PreservedBindings] exists. A
         * write set of several files makes one comparison for each declaration that it adds.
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
            val comparable =
                when (introduced.receiver) {
                    AddedImplicitReceiver.NONE ->
                        when (introduced.aliasUses) {
                            AddedAliasUses.LISTED -> true
                            AddedAliasUses.CONSTRUCTION_UNLISTED -> false
                        }
                    AddedImplicitReceiver.COMPANION_OBJECT -> false
                }
            if (!comparable) return Refinement.Rejected(BindingComparisonFailure.EDIT_NOT_COMPARABLE)
            if (reads.size != 1) return Refinement.Rejected(BindingComparisonFailure.SCOPE_NOT_COVERED)
            val added = CompilerGroundedSymbolEvidence.fromSelector(introduced.added)
            val counted =
                reads
                    .map { read -> usesInside(scope, added, introduced.added, read) }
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
    return added.scope == scope.search && added.constraints == SymbolDiscoveryConstraints.None
}

private fun usesInside(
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
    val imports =
        complete.batch.referenceOccurrences.filter { it.context.isImportDirective() }.map { it.occurrence }.toSet()
    val uses =
        (complete.batch.facts.map { it.occurrence } + complete.batch.referenceOccurrences.map { it.occurrence })
            .distinct()
            .filterNot(imports::contains)
    if (uses.any { !added.holds(it) }) {
        return Refinement.Rejected(BindingComparisonFailure.EXISTING_REFERENCE_CAPTURED)
    }
    return Refinement.Refined(uses.size)
}

/**
 * An import directive names a declaration and uses none. An import by name names each overload, so it is a reference to
 * an added overload although no call changes. Each use through the import is its own occurrence in the read.
 */
private fun RelationReferenceContext.isImportDirective(): Boolean =
    when (this) {
        RelationReferenceContext.IMPORT,
        RelationReferenceContext.ALIASED_IMPORT -> true
        RelationReferenceContext.TYPE,
        RelationReferenceContext.CODE,
        RelationReferenceContext.CALLABLE_REFERENCE,
        RelationReferenceContext.LABEL,
        RelationReferenceContext.COMPANION,
        RelationReferenceContext.FILE_ANNOTATION -> false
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
