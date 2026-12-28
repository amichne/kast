package conventions.closedflow

import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtTypeReference

/** One class, object or enum entry, and the types that it names as its parents. */
internal data class StateDeclaration(
    val name: DeclaredName,
    val parents: List<WrittenName>,
    val scope: NameScope,
    val closed: Boolean,
    /** An object or an enum entry is one value, so a call on it is not a factory. */
    val single: Boolean,
)

/** A fallback that gives the state [written], before the declaration of that state is known. */
internal data class FallbackState(val finding: OpenFlowFinding, val written: List<WrittenState>, val scope: NameScope)

internal fun KtClassOrObject.stateDeclaration(file: KtFile): StateDeclaration? {
    val owner = generateSequence(parent) { it.parent }.filterIsInstance<KtClassOrObject>().firstOrNull()
    val parents =
        if (this is KtEnumEntry) listOfNotNull(owner?.name?.let { WrittenName(it, emptyList()) })
        else superTypeListEntries.mapNotNull { it.typeReference }.mapNotNull(KtTypeReference::writtenName)
    return declaredName()?.let { name ->
        StateDeclaration(
            name = name,
            parents = parents,
            scope = nameScope(file),
            closed = hasModifier(KtTokens.SEALED_KEYWORD) || (this is KtClass && isEnum()),
            single = this is KtObjectDeclaration || this is KtEnumEntry,
        )
    }
}

/**
 * The closed types of the repository with their states. It finds the fallbacks that claim more than their code knows.
 *
 * A type that has a state for doubt can say that a question has no answer. A fallback knows only that each test failed,
 * so there it must give the doubt or a refusal. A type without a state for doubt still must not reach a certain state,
 * such as `Complete`, by a fallback when it can refuse.
 */
internal class OutcomeFamilies(declarations: List<StateDeclaration>) {
    private val declared = declarations.associateBy { it.name }

    private val families: Map<DeclaredName, Set<DeclaredName>> = declared.values.associate { it.name to familiesOf(it) }

    /** The meanings of the states of each closed type. */
    private val offered: Map<DeclaredName, Set<StateMeaning>> =
        families.entries
            .flatMap { (state, owners) -> owners.map { it to meaningOf(state.simple) } }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }

    fun claims(fallbacks: List<FallbackState>): List<OpenFlowFinding> =
        fallbacks.filter { fallback -> stateOf(fallback)?.let(::claimsCertainty) ?: false }.map { it.finding }

    private fun stateOf(fallback: FallbackState): DeclaredName? =
        fallback.written.firstNotNullOfOrNull { written ->
            val declaration = fallback.scope.declaration(written.name)
            when (written) {
                is WrittenState.Itself -> declaration
                is WrittenState.FactoryOwner -> declaration?.takeUnless { it.single }
            }?.name
        }

    private fun claimsCertainty(state: DeclaredName): Boolean {
        val owners = families[state].orEmpty()
        val meanings = (owners + state).map { meaningOf(it.simple) }
        if (StateMeaning.DOUBT in meanings || StateMeaning.REFUSAL in meanings) return false
        val beside = owners.flatMap { offered[it].orEmpty() }
        return StateMeaning.DOUBT in beside ||
            (meaningOf(state.simple) == StateMeaning.CERTAINTY && StateMeaning.REFUSAL in beside)
    }

    /**
     * Each closed type above [state], also through a parent that is open itself, such as an abstract class. A type
     * cannot be its own parent, but a wrong name could look like that.
     */
    private fun familiesOf(state: StateDeclaration): Set<DeclaredName> {
        val above = linkedMapOf(state.name to state)
        val open = ArrayDeque(listOf(state))
        while (open.isNotEmpty()) {
            val next = open.removeFirst()
            val parents = next.parents.mapNotNull { next.scope.declaration(it) }
            open += parents.filter { above.put(it.name, it) == null }
        }
        return above.values.filter { it.closed }.map { it.name }.toSet() - state.name
    }

    private fun NameScope.declaration(written: WrittenName): StateDeclaration? =
        meaningsOf(written).firstNotNullOfOrNull(declared::get)
}
