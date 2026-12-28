package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** What the indexes of the workspace and its libraries hold under one qualified name that they know. */
enum class DeclarationClassPresence {
    CLASS,

    /**
     * The name is a type alias in at least one source set, or a Java class that Kotlin gives its own name, such as
     * `java.lang.String`. A compiler type then names the other class.
     */
    OTHER_NAME,
}

data class DeclarationClassNamesRequest(val lease: SemanticReadAuthority, val names: Set<DeclarationClassName>)

/** A class in any owned root can carry the name, so an absent name rests on the whole workspace. */
fun DeclarationClassNamesRequest.evidenceSources(): EvidenceSources = EvidenceSources.WORKSPACE

/** Closed compiler-port output for one facts read. */
sealed interface DeclarationFactsCompilation {
    data class Read(val facts: DeclarationFacts) : DeclarationFactsCompilation

    data class Rejected(val reason: SymbolExactCompilerRejection) : DeclarationFactsCompilation
}

/** Closed compiler-port output for one name classification. */
sealed interface DeclarationClassNamesCompilation {
    /** Every requested name is a class or another name of one. */
    data class Classified(val names: Map<DeclarationClassName, DeclarationClassPresence>) :
        DeclarationClassNamesCompilation

    /** At least one requested name is no class of the workspace or its libraries. */
    data class Absent(val imported: ImportedSourceRoots) : DeclarationClassNamesCompilation

    /** At least one requested name is unknown, and [roots] hold source that no index covers. */
    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : DeclarationClassNamesCompilation

    data class Rejected(val reason: SymbolExactCompilerRejection) : DeclarationClassNamesCompilation
}

/** Host-neutral port of the native compiler adapter. No live compiler value leaves a call. */
interface DeclarationFactsCompilerPort {
    /** Establishes that the selector still names identical compiler evidence, then detaches its facts. */
    suspend fun read(request: ExactSymbolRequest): DeclarationFactsCompilation

    /** Classifies each requested name, so a misspelled name never gives a complete empty selection. */
    suspend fun classify(request: DeclarationClassNamesRequest): DeclarationClassNamesCompilation
}

sealed interface DeclarationFactsResult {
    data class Read(val facts: DeclarationFacts) : DeclarationFactsResult

    data class Rejected(val reason: SymbolExactRejection) : DeclarationFactsResult
}

sealed interface DeclarationClassNamesResult {
    data class Classified(val names: Map<DeclarationClassName, DeclarationClassPresence>) : DeclarationClassNamesResult

    data class Absent(val imported: ImportedSourceRoots) : DeclarationClassNamesResult

    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : DeclarationClassNamesResult

    data class Rejected(val reason: SymbolExactRejection) : DeclarationClassNamesResult
}

/** Declaration facts under current read authority. */
interface DeclarationFactsOperations {
    suspend fun read(request: ExactSymbolRequest): DeclarationFactsResult

    suspend fun classify(request: DeclarationClassNamesRequest): DeclarationClassNamesResult

    /** A composition without a facts reader proves no fact; each read is a closed rejection. */
    data object Unavailable : DeclarationFactsOperations {
        override suspend fun read(request: ExactSymbolRequest): DeclarationFactsResult =
            DeclarationFactsResult.Rejected(SymbolExactRejection.COMPILER_IDENTITY_UNAVAILABLE)

        override suspend fun classify(request: DeclarationClassNamesRequest): DeclarationClassNamesResult =
            DeclarationClassNamesResult.Rejected(SymbolExactRejection.COMPILER_IDENTITY_UNAVAILABLE)
    }
}
