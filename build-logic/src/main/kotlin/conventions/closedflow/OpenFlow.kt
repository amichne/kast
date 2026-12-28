package conventions.closedflow

/** The source that a form is counted in. A test fails in the build when its cast or its dropped result is wrong. */
enum class OpenFlowSource {
    ALL,
    PRODUCT,
}

/** A form that keeps a lambda, an expression, a failure or a check from being one closed value. */
enum class OpenFlow(val repair: String, val source: OpenFlowSource = OpenFlowSource.ALL) {
    ESCAPES_CLOSURE("this jump leaves a lambda that does not own it; give the lambda a result and decide outside it"),
    NESTED_IN_EXPRESSION("this jump leaves the middle of an expression; bind the value first, or combine the outcomes"),
    DISCARDS_REASON("this fallback returns no reason; return an outcome that names why the value is absent"),
    ERASES_OUTCOME("this adapter turns a named failure into null; keep the outcome"),
    DROPS_OUTCOME(
        "`val _ =` hides a result from its reader; handle each case, or mark a function whose result is optional " +
            "with @IgnorableReturnValue",
        OpenFlowSource.PRODUCT,
    ),
    ASSUMES_TYPE("this cast can fail at run time; carry the type, or test it with `is` or `as?`", OpenFlowSource.PRODUCT),
    CLAIMS_CERTAINTY(
        "this fallback gives a definite answer because no test succeeded; give the doubt or a refusal there, and " +
            "name the evidence for the definite answer",
        OpenFlowSource.PRODUCT,
    ),
    HIDES_RULES("this suppression hides more rules than it names; name each rule in a plain literal"),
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
