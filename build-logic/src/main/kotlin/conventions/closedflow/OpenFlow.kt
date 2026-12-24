package conventions.closedflow

/** A form that keeps a lambda, an expression, or a failure from being one closed value. */
enum class OpenFlow(val repair: String) {
    ESCAPES_CLOSURE("this jump leaves a lambda that does not own it; give the lambda a result and decide outside it"),
    NESTED_IN_EXPRESSION("this jump leaves the middle of an expression; bind the value first, or combine the outcomes"),
    DISCARDS_REASON("this fallback returns no reason; return an outcome that names why the value is absent"),
    ERASES_OUTCOME("this adapter turns a named failure into null; keep the outcome"),
}

data class OpenFlowFinding(val path: String, val line: Int, val form: OpenFlow)

enum class ClosedFlowBaselineFailure {
    INVALID_ROW,
    INVALID_PATH,
    UNKNOWN_FORM,
    INVALID_COUNT,
    DUPLICATE_ROW,
}

sealed interface ClosedFlowViolation {
    /** More than the recorded count. Every occurrence is listed, since a count does not say which one is new. */
    data class Added(val form: OpenFlow, val allowed: Int, val found: List<OpenFlowFinding>) : ClosedFlowViolation

    /** Fewer than the recorded count, so the row would let the form return unnoticed. */
    data class Stale(val path: String, val form: OpenFlow, val allowed: Int, val observed: Int) : ClosedFlowViolation

    data class InvalidBaseline(val row: Int, val reason: ClosedFlowBaselineFailure) : ClosedFlowViolation

    data class MalformedSource(val path: String, val line: Int) : ClosedFlowViolation
}

/** The text a person reads: where each form is, how to repair it, and the exact row that a repair leaves behind. */
internal fun ClosedFlowViolation.render(): List<String> =
    when (this) {
        is ClosedFlowViolation.Added ->
            listOf("${found.first().path}: ${found.size} $form, and the baseline permits $allowed. Repair: ${form.repair}.") +
                found.map { "  ${it.path}:${it.line}" }
        is ClosedFlowViolation.Stale ->
            listOf(
                "$path: the baseline permits $allowed $form, and the file has $observed. " +
                    if (observed == 0) "Delete the row." else "Lower the row to: $path\\t$form\\t$observed"
            )
        is ClosedFlowViolation.InvalidBaseline -> listOf("baseline row $row: $reason")
        is ClosedFlowViolation.MalformedSource -> listOf("$path:$line: the file is not valid Kotlin")
    }
