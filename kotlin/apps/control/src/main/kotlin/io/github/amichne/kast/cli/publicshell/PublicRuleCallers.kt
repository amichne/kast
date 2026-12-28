package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceFailureKind
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryOriginalEvidenceSummaryDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The declaration that holds an occurrence. Only the references that lead to a declaration key are read here. */
@Serializable
internal sealed interface RuleOwnershipDocument {
    @Serializable
    @SerialName("DECLARATION_OWNED")
    data class DeclarationOwned(val declaration: RuleOwnerDocument) : RuleOwnershipDocument

    /** A local declaration has no key, so its nearest container with a qualified name stands for it. */
    @Serializable
    @SerialName("LOCAL_DECLARATION_OWNED")
    data class LocalDeclarationOwned(val enclosing: RuleOwnerDocument) : RuleOwnershipDocument

    @Serializable @SerialName("FILE_SCOPED") data object FileScoped : RuleOwnershipDocument

    @Serializable @SerialName("UNAVAILABLE") data object Unavailable : RuleOwnershipDocument
}

/** An issued exact reference, copied unchanged; query admission owns its syntax. */
@Serializable internal data class RuleOwnerDocument(val selector: String)

/** Why a baseline cannot name the declaration that holds a call. */
@Serializable
internal enum class RuleCallerAbsence {
    /** No declaration holds the call, or Kast did not prove which one does. */
    NO_DECLARATION,
    LOCAL_DECLARATION,
    LIBRARY_DECLARATION,
    /** A generated source holds the call. */
    NOT_AUTHORED_SOURCE,
    UNSUPPORTED_SIGNATURE,
}

/** The caller of the target, as a committed file can name it. */
internal sealed interface RuleCaller {
    data class Keyed(val key: DeclarationKeyDocument) : RuleCaller

    data class Unnamed(val reason: RuleCallerAbsence) : RuleCaller
}

/** One direct call of the target and the declaration that holds it. */
internal data class RuleCall(val reference: RuleReferenceDocument, val caller: RuleCaller)

/** A row of the query for the keys of callers. Any other row type is outside its contract and fails the decode. */
@Serializable
private sealed interface RuleCallerRowDocument {
    @Serializable
    @SerialName("EXACT_SYMBOL")
    data class ExactSymbol(val ref: String, val key: QuerySymbolKeyDocument) : RuleCallerRowDocument
}

/** Reads the declaration key of each caller from the exact references that the occurrences name. */
internal fun RetainedPager.ruleCalls(references: List<RuleReferenceDocument>): Refinement<List<RuleCall>, SitesStop> {
    val callers =
        when (val read = callers(references.mapNotNull { it.ownership.reference() }.distinct())) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    val calls = mutableListOf<RuleCall>()
    for (reference in references) {
        val caller =
            when (val owner = reference.ownership.reference()) {
                null -> RuleCaller.Unnamed(RuleCallerAbsence.NO_DECLARATION)
                else -> callers[owner] ?: return refused(SitesRefusalReason.CALLER_KEY_MISSING)
            }
        calls += RuleCall(reference, caller)
    }
    return Refinement.Refined(calls)
}

private fun RetainedPager.callers(owners: List<String>): Refinement<Map<String, RuleCaller>, SitesStop> {
    val callers = mutableMapOf<String, RuleCaller>()
    for (chunk in owners.chunked(AFFECTED_SET_REFERENCES)) {
        val read =
            when (
                val answer =
                    read(
                        action = callerKeysAction(chunk),
                        output = callerKeyOutput,
                        row = RuleCallerRowDocument.serializer(),
                        admission = PageAdmission.PARTIAL,
                    )
            ) {
                is Refinement.Rejected -> return answer
                is Refinement.Refined -> answer.value
            }
        val answered = read.rows.associate { it.referenceAndCaller() }
        val open = chunk - answered.keys
        callers += answered
        if (read.qualified) {
            val summary = read.first.evidenceSummary ?: return refused(SitesRefusalReason.CALLER_KEYS_PARTIAL)
            if (!summary.refusesOnlyGenerated(open.size)) return refused(SitesRefusalReason.CALLER_KEYS_PARTIAL)
            callers += open.associateWith { RuleCaller.Unnamed(RuleCallerAbsence.NOT_AUTHORED_SOURCE) }
        }
    }
    return Refinement.Refined(callers)
}

/**
 * Whether each of the [open] references is a declaration in a generated source, and nothing else is missing.
 *
 * Kast issues the reference of a caller in the scope that found the call, but without generated sources
 * (`subjectScope`). In the same snapshot, only a caller in a generated source is then outside of its own scope.
 */
private fun QueryOriginalEvidenceSummaryDocument.refusesOnlyGenerated(open: Int): Boolean =
    failureCount.value == open &&
        omissionCount.value == 0 &&
        failureKinds.values.all { it == QueryEvidenceFailureKind.EXACT_REFERENCE } &&
        exactReasons.values.all { it == QueryExactFailureDocument.OUTSIDE_SCOPE }

private fun RuleCallerRowDocument.referenceAndCaller(): Pair<String, RuleCaller> =
    when (this) {
        is RuleCallerRowDocument.ExactSymbol -> ref to key.caller()
    }

private fun RuleOwnershipDocument.reference(): String? =
    when (this) {
        is RuleOwnershipDocument.DeclarationOwned -> declaration.selector
        is RuleOwnershipDocument.LocalDeclarationOwned -> enclosing.selector
        RuleOwnershipDocument.FileScoped,
        RuleOwnershipDocument.Unavailable -> null
    }

private fun QuerySymbolKeyDocument.caller(): RuleCaller =
    when (this) {
        is QuerySymbolKeyDocument.Available -> RuleCaller.Keyed(value)
        is QuerySymbolKeyDocument.Unavailable ->
            RuleCaller.Unnamed(
                when (reason) {
                    DeclarationKeyAbsenceDocument.LOCAL_DECLARATION -> RuleCallerAbsence.LOCAL_DECLARATION
                    DeclarationKeyAbsenceDocument.LIBRARY_DECLARATION -> RuleCallerAbsence.LIBRARY_DECLARATION
                    DeclarationKeyAbsenceDocument.NOT_AUTHORED_SOURCE -> RuleCallerAbsence.NOT_AUTHORED_SOURCE
                    DeclarationKeyAbsenceDocument.UNSUPPORTED_SIGNATURE -> RuleCallerAbsence.UNSUPPORTED_SIGNATURE
                }
            )
    }

internal fun RuleCaller.key(): DeclarationKeyDocument? =
    when (this) {
        is RuleCaller.Keyed -> key
        is RuleCaller.Unnamed -> null
    }

private val callerKeyOutput = CliOutput.Symbols(listOf(CliField.KEY))

/** `query --ref REF... --fields key --retain --accepted-completeness partial` with the page budget. */
internal fun callerKeysAction(references: List<String>): CliAction =
    CliAction.Run(
        source = CliSource.References(references),
        steps = null,
        terminalStep = CliTerminal.Emit(callerKeyOutput),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
        acceptedCompleteness = CliAcceptedCompleteness.PARTIAL,
    )
