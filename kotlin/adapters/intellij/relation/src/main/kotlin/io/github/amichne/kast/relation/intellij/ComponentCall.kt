package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry

/** Where one declaration is. Two declarations have equal places only if they are the same declaration. */
internal data class DeclarationPlace(
    val file: SymbolDiscoveryFileIdentity,
    val range: ExactDeclarationTextRange,
) {
    constructor(subject: RelationEndpoint) : this(subject.file, subject.range)

    constructor(evidence: CompilerGroundedSymbolEvidence) : this(evidence.file, evidence.range)
}

/** What K2 proves about the component function that one destructuring entry calls. It names no subject. */
internal sealed interface ComponentCallTarget {
    /** Whether confirmation can still find that the entry calls the declaration at [place]. */
    fun canBe(place: DeclarationPlace): Boolean

    /** The entry calls only [declarations]. An inherited function can have several. */
    data class Proven(val declarations: Set<DeclarationPlace>) : ComponentCallTarget {
        override fun canBe(place: DeclarationPlace): Boolean = place in declarations
    }

    /** K2 leaves the call open, so confirmation must decide the entry for each subject. */
    data object Open : ComponentCallTarget {
        override fun canBe(place: DeclarationPlace): Boolean = true
    }
}

/** One destructuring entry that calls `component{position + 1}`, detached from its syntax tree. */
internal data class ComponentCall(
    val position: Int,
    val entry: TextRange,
    val target: ComponentCallTarget,
)

/** The position from zero of an entry that calls a component function, or null for an ignored entry. */
internal fun KtDestructuringDeclarationEntry.calledPosition(): Int? =
    if (conventionRoles().isEmpty()) null
    else (parent as? KtDestructuringDeclaration)?.entries?.indexOf(this)?.takeIf { it >= 0 }

/**
 * Reads the target of [entry] as confirmation reads it, but for every subject at once. Confirmation answers that a
 * [ComponentCallTarget.Proven] entry does not call any subject outside its declarations. Each entry that confirmation
 * can leave unresolved is [ComponentCallTarget.Open].
 */
internal fun IntellijK2RelationProjection.componentCallTarget(
    entry: KtDestructuringDeclarationEntry
): ComponentCallTarget {
    val reference = entry.conventionReferences().singleOrNull()
    if (reference == null || entry.hasOpenConventionOperand(observation)) return ComponentCallTarget.Open
    val declarations = componentDeclarations(reference)
    val places =
        declarations.map(::project).filterIsInstance<IntellijRelationDeclarationProjection.Projected>().map {
            DeclarationPlace(it.evidence)
        }
    return if (places.isEmpty() || places.size != declarations.size) ComponentCallTarget.Open
    else ComponentCallTarget.Proven(places.toSet())
}

/** The called function and the source functions that it inherits, or none if K2 does not name each of them. */
private fun IntellijK2RelationProjection.componentDeclarations(reference: KtReference): List<PsiNamedElement> {
    val called = resolveConventionTargets(reference)
    val direct = called.filterIsInstance<IntellijK2ResolvedDeclaration.Found>().map { it.declaration }
    if (direct.size != called.size) return emptyList()
    return when (val merged = observation.mergedUse(reference)) {
        MergedUse.Unproven -> emptyList()
        is MergedUse.Proven -> direct + merged.declarations
    }
}
