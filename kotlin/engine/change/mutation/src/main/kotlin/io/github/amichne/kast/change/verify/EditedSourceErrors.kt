package io.github.amichne.kast.change.verify

import io.github.amichne.kast.diagnostic.contract.DiagnosticCode
import io.github.amichne.kast.diagnostic.contract.DiagnosticFact
import io.github.amichne.kast.diagnostic.contract.DiagnosticMessage
import io.github.amichne.kast.diagnostic.contract.DiagnosticSeverity

/** One-based position in the source text that the compiler checked. */
data class EditedSourcePosition internal constructor(val line: Int, val column: Int)

data class EditedSourceError(
    val position: EditedSourcePosition,
    val code: DiagnosticCode,
    val message: DiagnosticMessage,
)

/** Compiler errors of one edited file in source order. At least one error is present. */
class EditedSourceErrors
private constructor(
    val first: EditedSourceError,
    remaining: List<EditedSourceError>,
) {
    val all: List<EditedSourceError> = listOf(first) + remaining

    companion object {
        /** Binds facts to the exact text that the compiler read. A position outside that text proves another text. */
        fun observe(text: String, facts: List<DiagnosticFact>): EditedSourceErrorObservation {
            val errors =
                facts
                    .filter { it.severity == DiagnosticSeverity.ERROR }
                    .sortedWith(compareBy({ it.location.range.start.value }, { it.code.value }))
            if (errors.any { it.location.range.start.value > text.length })
                return EditedSourceErrorObservation.Unavailable
            val located = errors.map { fact ->
                EditedSourceError(text.positionAt(fact.location.range.start.value), fact.code, fact.message)
            }
            return if (located.isEmpty()) EditedSourceErrorObservation.NoErrors
            else EditedSourceErrorObservation.Observed(EditedSourceErrors(located.first(), located.drop(1)))
        }

        private fun String.positionAt(offset: Int): EditedSourcePosition {
            val before = substring(0, offset)
            return EditedSourcePosition(
                line = before.count { it == '\n' } + 1,
                column = offset - (before.lastIndexOf('\n') + 1) + 1,
            )
        }
    }
}

sealed interface EditedSourceErrorObservation {
    data class Observed(val errors: EditedSourceErrors) : EditedSourceErrorObservation

    data object NoErrors : EditedSourceErrorObservation

    data object Unavailable : EditedSourceErrorObservation
}
