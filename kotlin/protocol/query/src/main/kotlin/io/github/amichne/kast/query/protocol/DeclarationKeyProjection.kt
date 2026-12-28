package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.DeclarationKeyAbsence
import io.github.amichne.kast.symbol.contract.DeclarationKeyAvailability
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** The key that this declaration has, or the reason that it has none. */
internal fun SymbolSelector.keyDocument(): QuerySymbolKeyDocument =
    when (val availability = DeclarationKey.of(this)) {
        is DeclarationKeyAvailability.Available ->
            QuerySymbolKeyDocument.Available(DeclarationKeyDocument.from(availability.key))
        is DeclarationKeyAvailability.Unavailable ->
            QuerySymbolKeyDocument.Unavailable(
                when (availability.reason) {
                    DeclarationKeyAbsence.LOCAL_DECLARATION -> DeclarationKeyAbsenceDocument.LOCAL_DECLARATION
                    DeclarationKeyAbsence.LIBRARY_DECLARATION -> DeclarationKeyAbsenceDocument.LIBRARY_DECLARATION
                }
            )
    }
