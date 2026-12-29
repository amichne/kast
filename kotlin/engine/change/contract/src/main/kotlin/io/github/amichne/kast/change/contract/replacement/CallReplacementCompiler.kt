package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** One key of a recipe and the declaration that it selects in this snapshot. */
data class SelectedDeclaration(val key: DeclarationKey.Source, val selector: SymbolSelector)

data class SelectedRecipe(
    val old: SelectedDeclaration,
    val new: SelectedDeclaration,
    val constructors: List<SelectedDeclaration>,
)

/** A property of a declaration that a recipe cannot express. Kast refuses such a recipe before it reads a use. */
enum class UnsupportedDeclarationShape {
    NOT_KOTLIN_SOURCE,
    /** A class or another function holds the function, so a call can need an instance that the recipe does not name. */
    NOT_TOP_LEVEL,
    EXTENSION,
    CONTEXT_PARAMETERS,
    VARIABLE_ARGUMENTS,
    /** The constructor belongs to an inner class, so a call needs an instance of the outer class. */
    INNER_CLASS,
}

enum class CallReplacementCompilerFailure {
    PROJECT_UNAVAILABLE,
    /** The source no longer has a selected declaration or reference at its place. */
    SOURCE_CHANGED,
    COMPILER_UNAVAILABLE,
}

sealed interface SignatureReadFailure {
    data class Unsupported(val declaration: DeclarationKey.Source, val shape: UnsupportedDeclarationShape) :
        SignatureReadFailure

    data class Unavailable(val failure: CallReplacementCompilerFailure) : SignatureReadFailure
}

/** The compiler facts that a dry run reads. Neither operation changes a file. */
interface CallReplacementCompiler {
    fun signatures(recipe: SelectedRecipe): Refinement<RecipeSignatures, SignatureReadFailure>

    /**
     * Gives each reference of [selection] exactly one entry. A change in the result passed the compiler in memory. Each
     * use in [waived] stays, and the compiler reads the changes around it with that use unchanged.
     */
    suspend fun plan(
        replacement: BoundCallReplacement,
        recipe: SelectedRecipe,
        selection: Set<RelationOccurrence>,
        waived: Set<RelationOccurrence>,
    ): Refinement<List<PlannedReference>, CallReplacementCompilerFailure>
}
