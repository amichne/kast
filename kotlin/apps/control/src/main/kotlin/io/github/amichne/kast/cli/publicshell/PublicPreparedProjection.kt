package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json

/**
 * Projects the prepared output of [command] through its --jq filter, when it has one. A failed filter keeps a qualified
 * or rejected answer's own document; stderr states the completeness that the exit status keeps.
 */
internal fun prepareProjectedPublicCli(
    command: PublicCliCommand,
    executor: PublicJqExecutor,
    diagnostic: (String) -> Unit,
    prepare: () -> PublicPreparedOutput,
): PublicPreparedOutput =
    when (val projection = command.projection) {
        PublicOutputProjection.Unfiltered -> prepare()
        is PublicOutputProjection.Jq ->
            when (val engine = PublicJqEngine.prepare(projection.options, executor)) {
                is Refinement.Rejected -> {
                    diagnostic("kast: ${engine.failure.failure}. ${engine.failure.guidance}")
                    engine.failure.prepared()
                }
                is Refinement.Refined -> {
                    val original = prepare()
                    when (val projected = engine.value.project(original).presented()) {
                        is Refinement.Refined -> projected.value.alsoNoteAnswer(diagnostic)
                        is Refinement.Rejected -> {
                            diagnostic("kast: ${projected.failure.failure}. ${projected.failure.guidance}")
                            original.afterProjectionFailure(projected.failure, diagnostic)
                        }
                    }
                }
            }
    }

/** Applies the presentation byte limit here, so a qualified or rejected answer can still fall back to its document. */
private fun Refinement<PublicPreparedOutput, PublicJqRejection>.presented():
    Refinement<PublicPreparedOutput, PublicJqRejection> {
    val projected = (this as? Refinement.Refined)?.value ?: return this
    val content = projected.content as? PublicOutputContent.Projection ?: return this
    return if (projected.text.toByteArray(Charsets.UTF_8).size >= content.limits.bytes)
        Refinement.Rejected(
            jqRejection(PublicJqFailure.BYTE_LIMIT, PublicJqStage.PRESENTATION, content.limits)
                .copy(recovery = content.recovery)
        )
    else this
}

/**
 * A failed filter on a partial or rejected answer prints that answer's own document, with its completeness, exit
 * status, and recovery. Any other answer prints the jq rejection, which carries a complete answer when time ran out.
 */
private fun PublicPreparedOutput.afterProjectionFailure(
    failure: PublicJqRejection,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput =
    when (answer) {
        PublicSemanticAnswer.ABSENT ->
            if (failure.failure.exit == PublicShellExit.ELAPSED) {
                diagnostic(
                    "kast: the filter did not finish, so the complete document follows under .answer. " +
                        "The query does not need to run again."
                )
                failure.copy(answer = Json.parseToJsonElement(text)).prepared()
            } else failure.prepared()
        PublicSemanticAnswer.PARTIAL,
        PublicSemanticAnswer.FINDING,
        PublicSemanticAnswer.REJECTED -> {
            diagnostic(
                "kast: the projection failed, so the original ${answer.name.lowercase()} document follows " +
                    "with its exit status and recovery."
            )
            this
        }
    }

/** A projection drops the document's own completeness, so stderr states the completeness the exit status keeps. */
private fun PublicPreparedOutput.alsoNoteAnswer(diagnostic: (String) -> Unit): PublicPreparedOutput {
    when (answer) {
        PublicSemanticAnswer.PARTIAL ->
            diagnostic(
                "kast: the projection holds the proven rows of a partial document. " +
                    "Its coverage is incomplete; the exit status keeps that."
            )
        PublicSemanticAnswer.REJECTED ->
            diagnostic(
                "kast: the projection reads a rejected answer. It proves no result; " +
                    "the exit status keeps the rejection."
            )
        PublicSemanticAnswer.FINDING,
        PublicSemanticAnswer.ABSENT -> Unit
    }
    return this
}
