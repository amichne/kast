package io.github.amichne.kast.coordinator.schema

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Deterministic JSON used only for contract identity and bounded process exchange. */
internal fun canonicalJson(element: JsonElement): String = buildString { appendCanonical(element) }

private fun StringBuilder.appendCanonical(element: JsonElement) {
    when (element) {
        is JsonObject -> {
            append('{')
            element.entries
                .sortedBy { it.key }
                .forEachIndexed { index, (key, value) ->
                    if (index > 0) append(',')
                    append(JsonPrimitive(key)).append(':')
                    appendCanonical(value)
                }
            append('}')
        }
        is JsonArray -> {
            append('[')
            element.forEachIndexed { index, value ->
                if (index > 0) append(',')
                appendCanonical(value)
            }
            append(']')
        }
        else -> append(element)
    }
}
