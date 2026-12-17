package io.github.amichne.kast.distribution.output

import io.github.amichne.kast.distribution.contract.configuration.CliOutputFailure
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One strict JSON value at the dynamic user-projection boundary; no canonical response schema is implied. */
class JsonProjectionDocument private constructor(val text: String, private val tree: JsonElement) {
    /** Admit a codec's re-encoding only after exact values, signed zero and shape have survived it. */
    fun reencoded(text: String): Refinement<JsonProjectionDocument, CliOutputFailure> =
        when (val decoded = parse(text)) {
            is Refinement.Rejected -> decoded
            is Refinement.Refined ->
                if (sameJsonValues(tree, decoded.value.tree)) decoded
                else Refinement.Rejected(CliOutputFailure.OUTPUT_VALUE_LOSS)
        }

    companion object {
        fun parse(text: String): Refinement<JsonProjectionDocument, CliOutputFailure> =
            try {
                val tree = Json.parseToJsonElement(text)
                if (strictTree(tree)) Refinement.Refined(JsonProjectionDocument(text, tree))
                else Refinement.Rejected(CliOutputFailure.OUTPUT_ENCODING_REJECTED)
            } catch (_: IllegalArgumentException) {
                Refinement.Rejected(CliOutputFailure.OUTPUT_ENCODING_REJECTED)
            }
    }
}

/** Iteration avoids making projection depth a recursive call-stack limit. */
private fun strictTree(tree: JsonElement): Boolean {
    val pending = ArrayDeque<JsonElement>()
    pending.add(tree)
    while (pending.isNotEmpty()) {
        when (val value = pending.removeLast()) {
            is JsonObject -> pending.addAll(value.values)
            is JsonArray -> pending.addAll(value)
            is JsonPrimitive -> if (!strictPrimitive(value)) return false
        }
    }
    return true
}

private fun strictPrimitive(value: JsonPrimitive): Boolean =
    value.isString || value.content in listOf("true", "false", "null") || jsonNumber.matches(value.content)

private val jsonNumber = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

/** Iteration avoids making projection depth a second recursive call-stack limit. */
private fun sameJsonValues(original: JsonElement, decoded: JsonElement): Boolean {
    val pending = ArrayDeque<Pair<JsonElement, JsonElement>>()
    pending.add(original to decoded)
    while (pending.isNotEmpty()) {
        val (left, right) = pending.removeLast()
        if (!enqueueMatchingValues(left, right, pending)) return false
    }
    return true
}

private fun enqueueMatchingValues(
    left: JsonElement,
    right: JsonElement,
    pending: ArrayDeque<Pair<JsonElement, JsonElement>>,
): Boolean =
    when (left) {
        is JsonObject ->
            if (right is JsonObject && left.keys == right.keys) {
                left.forEach { (key, value) -> pending.add(value to right.getValue(key)) }
                true
            } else false
        is JsonArray ->
            if (right is JsonArray && left.size == right.size) {
                left.indices.forEach { pending.add(left[it] to right[it]) }
                true
            } else false
        is JsonPrimitive -> right is JsonPrimitive && samePrimitive(left, right)
    }

private fun samePrimitive(left: JsonPrimitive, right: JsonPrimitive): Boolean =
    when {
        left.isString || right.isString -> left.isString == right.isString && left.content == right.content
        left == JsonNull || right == JsonNull -> left == right
        left.content in listOf("true", "false") || right.content in listOf("true", "false") -> left == right
        else -> sameNumber(left.content, right.content)
    }

private fun sameNumber(left: String, right: String): Boolean {
    val number = left.toBigDecimalOrNull() ?: return false
    val other = right.toBigDecimalOrNull() ?: return false
    if (number.compareTo(other) != 0) return false
    return number.signum() != 0 || left.startsWith('-') == right.startsWith('-')
}
