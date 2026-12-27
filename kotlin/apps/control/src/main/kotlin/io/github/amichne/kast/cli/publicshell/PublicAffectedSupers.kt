package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.publicshell.PageAdmission.COMPLETE
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.wire.presentation.CompilerSignatureCliDocument

/** What a changed declaration is: lines the diff changes, or a member that a changed declaration overrides. */
internal sealed interface AffectedChange {
    data class Declared(val first: Int, val last: Int) : AffectedChange

    /** A call bound to the member can dispatch to [by], which the diff changes. */
    data class Overridden(val by: String) : AffectedChange
}

/** A declaration whose uses are listed. [qualified] marks one whose listing or supers list is not proven complete. */
internal data class AffectedTarget(
    val ref: String,
    val kind: AffectedKind,
    val file: String,
    val name: String,
    val change: AffectedChange,
    val qualified: Boolean,
)

/** The members that changed declarations override, and each supers list that is not proven complete. */
internal sealed interface AffectedSupers {
    data class Listed(val members: List<AffectedTarget>, val unproven: List<String>) : AffectedSupers

    /** A supers row that cannot be named stops the walk; no member is listed. */
    data class Rejected(val refusal: AffectedRowRefusal) : AffectedSupers
}

/**
 * Finds each member that a changed function or property overrides. Kotlin requires the override modifier, so a Kotlin
 * declaration whose lines do not hold it overrides nothing and costs no read. Java marks no override, so each Java
 * function or property is read. Kast's supers relation decides. A member is listed once, and not at all when the diff
 * changes it itself.
 */
internal class AffectedSupersWalk(
    private val pager: RetainedPager,
    private val files: SitesFiles,
    private val readers: AffectedReaders,
) {
    private val sources = mutableMapOf<String, SitesSourceLines?>()

    fun walk(changed: List<AffectedTarget>): AffectedSupers {
        val listed = changed.mapTo(mutableSetOf()) { it.ref }
        val members = mutableListOf<AffectedTarget>()
        val unproven = mutableListOf<String>()
        val overriding = changed.filter(::mayOverride)
        val reads = readers.each(overriding) { pager.read(supersAction(it.ref), supersOutput, rowSerializer, COMPLETE) }
        for ((declaration, read) in overriding.zip(reads)) {
            val supers =
                when (read) {
                    is Refinement.Rejected -> null
                    is Refinement.Refined -> read.value
                }
            if (supers == null || !supers.first.proven(supers.evidenceComplete)) unproven += declaration.name
            when (val named = members(supers?.rows.orEmpty(), declaration)) {
                is Refinement.Rejected -> return AffectedSupers.Rejected(named.failure)
                is Refinement.Refined -> members += named.value.filter { listed.add(it.ref) }
            }
        }
        return AffectedSupers.Listed(members, unproven)
    }

    /** The member each row names; the first row that cannot be named stops the walk. */
    private fun members(
        rows: List<AffectedRowDocument>,
        overriding: AffectedTarget,
    ): Refinement<List<AffectedTarget>, AffectedRowRefusal> {
        val members = mutableListOf<AffectedTarget>()
        for (row in rows) {
            when (val named = member(row, overriding)) {
                is Refinement.Rejected -> return named
                is Refinement.Refined -> members += named.value
            }
        }
        return Refinement.Refined(members)
    }

    /** A changed function or property in Java, or in Kotlin with the override modifier on one of its lines. */
    private fun mayOverride(declaration: AffectedTarget): Boolean {
        val lines = declaration.change as? AffectedChange.Declared ?: return false
        if (declaration.kind != AffectedKind.FUNCTION && declaration.kind != AffectedKind.PROPERTY) return false
        return declaration.file.endsWith(".java") || overrides(declaration.file, lines)
    }

    private fun overrides(file: String, lines: AffectedChange.Declared): Boolean {
        val source = lines(file) ?: return true
        return (lines.first..lines.last).any { line -> source.text(line)?.let(overrideWord::containsMatchIn) == true }
    }

    private fun lines(file: String): SitesSourceLines? =
        sources.getOrPut(file) { files.read(file)?.let(SitesSourceLines::of) }

    /**
     * The member a row names, labelled by its qualified name. A local member, such as one inside an object expression,
     * has none: its label names its variant, its simple name and its file and line.
     */
    private fun member(
        row: AffectedRowDocument,
        overriding: AffectedTarget,
    ): Refinement<AffectedTarget, AffectedRowRefusal> {
        val symbol =
            when (row) {
                is AffectedRowDocument.ExactSymbol -> row
            }
        if (!exactReference.containsMatchIn(symbol.ref))
            return Refinement.Rejected(AffectedRowRefusal.EXACT_REF_UNAVAILABLE)
        val location = symbol.location ?: return Refinement.Rejected(AffectedRowRefusal.LOCATION_UNAVAILABLE)
        val label: Refinement<String, AffectedRowRefusal> =
            when (val signature = symbol.signature) {
                null -> Refinement.Rejected(AffectedRowRefusal.SIGNATURE_UNAVAILABLE)
                is CompilerSignatureCliDocument.Function -> Refinement.Refined(signature.qualifiedIdentity)
                is CompilerSignatureCliDocument.Property -> Refinement.Refined(signature.qualifiedIdentity)
                is CompilerSignatureCliDocument.TypeAlias -> Refinement.Refined(signature.qualifiedIdentity)
                is CompilerSignatureCliDocument.ClassLike -> Refinement.Refined(signature.qualifiedIdentity)
                is CompilerSignatureCliDocument.EnumEntry -> Refinement.Refined(signature.qualifiedIdentity)
                is CompilerSignatureCliDocument.LocalFunction -> local("local function", symbol, location)
                is CompilerSignatureCliDocument.LocalProperty -> local("local property", symbol, location)
                is CompilerSignatureCliDocument.AnonymousObject -> local("anonymous object", symbol, location)
                is CompilerSignatureCliDocument.LocalClass -> local("local class", symbol, location)
            }
        return when (label) {
            is Refinement.Rejected -> label
            is Refinement.Refined ->
                Refinement.Refined(
                    AffectedTarget(
                        ref = symbol.ref,
                        kind = overriding.kind,
                        file = location.file,
                        name = label.value,
                        change = AffectedChange.Overridden(overriding.name),
                        qualified = overriding.qualified,
                    )
                )
        }
    }

    private fun local(
        variant: String,
        symbol: AffectedRowDocument.ExactSymbol,
        location: AffectedLocationDocument,
    ): Refinement<String, AffectedRowRefusal> {
        val name =
            symbol.name?.takeIf { it.isNotEmpty() } ?: return Refinement.Rejected(AffectedRowRefusal.NAME_UNAVAILABLE)
        val line =
            lines(location.file)?.place(location.range.startInclusive)?.line
                ?: when (val kast = pager.line(symbol.ref)) {
                    is Refinement.Rejected -> return Refinement.Rejected(AffectedRowRefusal.LINE_UNAVAILABLE)
                    is Refinement.Refined -> kast.value
                }
        return Refinement.Refined("$variant $name at ${location.file}:$line")
    }
}

private val overrideWord = Regex("(^|[^A-Za-z0-9_])override([^A-Za-z0-9_]|$)")
private val exactReference = Regex("^exact:v[0-9]")

private val supersOutput = CliOutput.Symbols(listOf(CliField.NAME, CliField.SIGNATURE, CliField.LOCATION))

/** `query --ref REF --relation supers --fields name,signature,location --retain` with the page budget. */
internal fun supersAction(reference: String): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(reference)),
        steps = listOf(CliExpandRelation(CliRelation.SUPERS)),
        terminalStep = CliTerminal.Emit(supersOutput),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
    )
