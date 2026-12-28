package io.github.amichne.kast.query.protocol

internal sealed interface SelectorDocumentAdmission<out Value> {
    data class Admitted<Value>(val value: Value) : SelectorDocumentAdmission<Value>

    data object Rejected : SelectorDocumentAdmission<Nothing>
}
