package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.symbol.contract.DeclarationKeyAbsence
import io.github.amichne.kast.symbol.contract.DeclarationKeyAvailability
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** The key document of a row, or nothing when the output does not select the field. */
internal fun QueryReferenceAuthority.selectedKey(
    output: QueryOutputDocument.Symbols,
    selector: SymbolSelector,
): QuerySymbolKeyDocument? = if (QuerySymbolFieldDocument.KEY in output.fields.values) keyDocument(selector) else null

/** The key that the declaration has, or the reason that it has none. */
private fun QueryReferenceAuthority.keyDocument(selector: SymbolSelector): QuerySymbolKeyDocument =
    when (val availability = declarationKey(selector)) {
        is DeclarationKeyAvailability.Available ->
            QuerySymbolKeyDocument.Available(DeclarationKeyDocument.from(availability.key))
        is DeclarationKeyAvailability.Unavailable ->
            QuerySymbolKeyDocument.Unavailable(
                when (availability.reason) {
                    DeclarationKeyAbsence.LOCAL_DECLARATION -> DeclarationKeyAbsenceDocument.LOCAL_DECLARATION
                    DeclarationKeyAbsence.LIBRARY_DECLARATION -> DeclarationKeyAbsenceDocument.LIBRARY_DECLARATION
                    DeclarationKeyAbsence.NOT_AUTHORED_SOURCE -> DeclarationKeyAbsenceDocument.NOT_AUTHORED_SOURCE
                    DeclarationKeyAbsence.UNSUPPORTED_SIGNATURE -> DeclarationKeyAbsenceDocument.UNSUPPORTED_SIGNATURE
                }
            )
    }
