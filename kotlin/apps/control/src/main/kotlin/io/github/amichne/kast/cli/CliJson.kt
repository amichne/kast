package io.github.amichne.kast.cli

/** One admitted process output document. */
sealed interface CliProcessOutput : io.github.amichne.kast.protocol.wire.presentation.OutputDocument

/** Explicit absence selected only when an interactive child owns process output. */
internal data object CliDelegatedProcessOutput : CliProcessOutput {
    override val value: String = ""
}

/** Stable non-blank local metadata ready for stdout. */
class CliTextDocument private constructor(override val value: String) : CliProcessOutput {
    companion object {
        /**
         * Proof transition: `String -> CliTextDocumentAdmission`.
         *
         * Establishes a non-blank process text document. [CliTextDocumentFailure] is the closed expected failure. Raw
         * rendered text is admitted only at local output boundaries.
         */
        internal fun admit(value: String): CliTextDocumentAdmission =
            if (value.isBlank()) {
                CliTextDocumentAdmission.Rejected(CliTextDocumentFailure.BLANK)
            } else {
                CliTextDocumentAdmission.Admitted(CliTextDocument(value))
            }
    }
}

internal enum class CliTextDocumentFailure {
    BLANK
}

internal sealed interface CliTextDocumentAdmission {
    data class Admitted(val document: CliTextDocument) : CliTextDocumentAdmission

    data class Rejected(val failure: CliTextDocumentFailure) : CliTextDocumentAdmission
}
