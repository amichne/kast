package io.github.amichne.kast.diagnostic.intellij.inspection

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText

private const val LONGEST_INSPECTION_TEXT = 500

/** Text of an inspection, which a plugin writes. It can be blank or very long, and [name] stands in for a blank one. */
internal fun inspectionText(raw: String, name: String): ProtocolText =
    admittedText(raw.trim().take(LONGEST_INSPECTION_TEXT).ifBlank { name })

/** Text that is bounded and not blank by its origin, such as the identity of an inspection or a path. */
internal fun admittedText(raw: String): ProtocolText =
    when (val parsed = ProtocolText.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("An inspection text is not valid: ${parsed.failure}")
    }

internal fun admittedOffset(raw: Int): ProtocolOffset =
    when (val parsed = ProtocolOffset.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("An inspection offset is not valid: ${parsed.failure}")
    }

/** A list that its producer already limited. */
internal fun <Value> admittedList(values: List<Value>): BoundedProtocolList<Value> =
    when (val created = BoundedProtocolList.create(values)) {
        is Refinement.Refined -> created.value
        is Refinement.Rejected -> error("An inspection list is not valid: ${created.failure}")
    }
