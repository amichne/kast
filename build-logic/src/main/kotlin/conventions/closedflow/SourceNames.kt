package conventions.closedflow

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType

/** The last segment of a name, such as `Complete`. */
@JvmInline
internal value class SimpleName(val value: String) {
    /** `CompilerProven` and `COMPILER_PROVEN` have the same words. */
    fun words(): List<String> =
        (if (value == value.uppercase()) value.split('_') else value.split(CAPITAL)).map { it.lowercase() }

    private companion object {
        val CAPITAL = Regex("(?<=[a-z0-9])(?=[A-Z])")
    }
}

/** The full name of a declaration, such as `kast.Coverage.Complete`. */
@JvmInline
internal value class DeclaredName(val value: String) {
    val simple: SimpleName
        get() = SimpleName(value.substringAfterLast('.'))

    operator fun plus(written: WrittenName): DeclaredName =
        DeclaredName(if (value.isEmpty()) written.text else "$value.${written.text}")
}

/** A name as source writes it, with at least one segment: `Coverage.Complete`. */
internal data class WrittenName(val first: String, val rest: List<String>) {
    val text: String
        get() = (listOf(first) + rest).joinToString(".")
}

/**
 * The names that one place in a file can use. The order is the order in which Kotlin tries them: the declarations
 * around the place, the explicit imports, the package, and the star imports. Inherited nested names are not known.
 */
internal data class NameScope(
    private val around: List<DeclaredName>,
    private val imports: Map<String, DeclaredName>,
    private val wide: List<DeclaredName>,
) {
    fun meaningsOf(written: WrittenName): List<DeclaredName> =
        around.map { it + written } +
            listOfNotNull(imports[written.first]?.let { written.below(it) }) +
            wide.map { it + written }

    private fun WrittenName.below(import: DeclaredName): DeclaredName =
        rest.fold(import) { name, segment -> name + WrittenName(segment, emptyList()) }
}

internal fun KtFile.packageName(): DeclaredName = DeclaredName(packageFqName.asString())

/** Null for a declaration without a name of its own, such as an anonymous object. */
internal fun KtClassOrObject.declaredName(): DeclaredName? = fqName?.let { DeclaredName(it.asString()) }

internal fun PsiElement.nameScope(file: KtFile): NameScope {
    val named = file.importDirectives.filter { !it.isAllUnder }
    return NameScope(
        around =
            generateSequence(this) { it.parent }
                .filterIsInstance<KtClassOrObject>()
                .mapNotNull { it.declaredName() }
                .toList(),
        imports =
            named
                .mapNotNull { import ->
                    val target = import.importedFqName
                    val name = import.importedName?.asString()
                    if (target == null || name == null) null else name to DeclaredName(target.asString())
                }
                .toMap(),
        wide =
            listOf(file.packageName()) +
                file.importDirectives
                    .filter { it.isAllUnder }
                    .mapNotNull { it.importedFqName }
                    .map { DeclaredName(it.asString()) } +
                DeclaredName(""),
    )
}

internal fun KtTypeReference.writtenName(): WrittenName? {
    val segments =
        generateSequence(typeElement as? KtUserType) { it.qualifier }
            .mapNotNull { it.referencedName }
            .toList()
            .reversed()
    return writtenName(segments)
}

/** A name in an expression that can hold the state of its value. */
internal sealed interface WrittenState {
    val name: WrittenName

    /** The state itself: `Complete` or `Complete(rows)`. */
    data class Itself(override val name: WrittenName) : WrittenState

    /** The class that has the called function: `Proven` in `Proven.of(rows)`. */
    data class FactoryOwner(override val name: WrittenName) : WrittenState
}

/** `Peer.LIVE.name` reads a property of a state, and a call on the result of another call names no state. */
internal fun KtExpression.writtenStates(): List<WrittenState> {
    val path = path()
    val called = this is KtCallExpression || (this as? KtDotQualifiedExpression)?.selectorExpression is KtCallExpression
    return listOfNotNull(
        writtenName(path)?.let(WrittenState::Itself),
        if (called) writtenName(path.dropLast(1))?.let(WrittenState::FactoryOwner) else null,
    )
}

private fun KtExpression.path(): List<String> {
    val selectors =
        generateSequence(this) { (it as? KtDotQualifiedExpression)?.receiverExpression }
            .map { (it as? KtDotQualifiedExpression)?.selectorExpression ?: it }
            .toList()
    val names = selectors.mapIndexed { index, selector ->
        // Only the last segment can be a call.
        val named = if (index == 0 && selector is KtCallExpression) selector.calleeExpression else selector
        (named as? KtNameReferenceExpression)?.getReferencedName()
    }
    return if (names.any { it == null }) emptyList() else names.filterNotNull().reversed()
}

private fun writtenName(segments: List<String>): WrittenName? =
    segments.firstOrNull()?.let { WrittenName(it, segments.drop(1)) }
