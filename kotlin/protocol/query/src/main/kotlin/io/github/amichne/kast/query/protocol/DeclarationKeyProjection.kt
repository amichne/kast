package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.symbol.contract.DeclarationKeyAbsence
import io.github.amichne.kast.symbol.contract.DeclarationKeyAvailability
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** The key that the declaration has, or the reason that it has none. */
internal fun QueryReferenceAuthority.keyDocument(selector: SymbolSelector): QuerySymbolKeyDocument =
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
