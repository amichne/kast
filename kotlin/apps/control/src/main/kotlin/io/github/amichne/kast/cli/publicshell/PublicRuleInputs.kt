package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import java.io.InputStream
import java.nio.file.Path
import java.time.LocalDate

internal fun readRule(file: String, directory: Path): Refinement<Rule, RuleFileFailure> =
    when (val read = readDocument(PublicCliInput.File(file), InputStream.nullInputStream(), directory)) {
        is Refinement.Rejected -> Refinement.Rejected(RuleFileFailure.Unread(read.failure))
        is Refinement.Refined -> admitRuleFile(read.value)
    }

internal fun readBaseline(
    file: PublicCliBaseline,
    rule: Rule,
    directory: Path,
    today: () -> LocalDate,
): Refinement<RuleCheckBaseline, RuleBaselineFailure> =
    when (file) {
        PublicCliBaseline.None -> Refinement.Refined(RuleCheckBaseline.None)
        is PublicCliBaseline.File ->
            readAcceptedCalls(path = file.path, rule = rule, directory = directory, today = today)
    }

internal fun readAcceptedCalls(
    path: String,
    rule: Rule,
    directory: Path,
    today: () -> LocalDate,
): Refinement<RuleCheckBaseline.Accepted, RuleBaselineFailure> =
    when (val read = readDocument(PublicCliInput.File(path), InputStream.nullInputStream(), directory)) {
        is Refinement.Rejected -> Refinement.Rejected(RuleBaselineFailure.Unread(read.failure))
        is Refinement.Refined ->
            when (val admitted = RuleBaseline.admit(read.value, rule)) {
                is Refinement.Rejected -> admitted
                is Refinement.Refined -> Refinement.Refined(RuleCheckBaseline.Accepted(admitted.value, today()))
            }
    }
