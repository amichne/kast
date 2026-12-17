package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement

/** A normalized workspace-relative set path: `/`-separated, without `.`, `..`, or empty segments. */
@JvmInline
value class DeclaredEffectSetPath private constructor(val value: String) : Comparable<DeclaredEffectSetPath> {
    override fun compareTo(other: DeclaredEffectSetPath): Int = value.compareTo(other.value)

    companion object {
        fun parse(raw: String): Refinement<DeclaredEffectSetPath, CallbackEffectPatternFailure> =
            when (val segments = relativeSegments(raw)) {
                is Refinement.Rejected -> segments
                is Refinement.Refined ->
                    if (segments.value.any { segment -> segment.any { it in GLOB_CHARACTERS } })
                        Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
                    else Refinement.Refined(DeclaredEffectSetPath(raw))
            }
    }
}

enum class CallbackEffectPatternFailure {
    OUTSIDE_WORKSPACE,
    INVALID,
}

/**
 * A manifest entry admitted as workspace-relative. [base] is the longest literal directory prefix; expansion walks only
 * under it and matches the remaining segments with `*`, `?`, and `**`.
 */
class DeclaredEffectSetGlob
private constructor(val pattern: DeclaredEffectSetPatternDocument, val segments: List<String>) {
    val base: List<String>
        get() = segments.dropLast(1).takeWhile { segment -> segment.none { it in GLOB_CHARACTERS } }

    /** Whether [path] matches every segment of this glob. */
    fun matches(path: DeclaredEffectSetPath): Boolean = matchSegments(segments, path.value.split('/'))

    companion object {
        fun parse(
            pattern: DeclaredEffectSetPatternDocument
        ): Refinement<DeclaredEffectSetGlob, CallbackEffectPatternFailure> =
            when (val segments = relativeSegments(pattern.value)) {
                is Refinement.Rejected -> segments
                is Refinement.Refined ->
                    if (segments.value.any { it.contains("**") && it != "**" } || segments.value.last() == "**")
                        Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
                    else Refinement.Refined(DeclaredEffectSetGlob(pattern, segments.value))
            }
    }
}

private fun relativeSegments(raw: String): Refinement<List<String>, CallbackEffectPatternFailure> {
    if (raw.startsWith("/") || raw.startsWith("~") || WINDOWS_ROOT.containsMatchIn(raw))
        return Refinement.Rejected(CallbackEffectPatternFailure.OUTSIDE_WORKSPACE)
    if (raw.isEmpty() || raw.contains('\\') || raw.any { it.isISOControl() })
        return Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
    val segments = raw.split('/')
    if (segments.any { it == ".." }) return Refinement.Rejected(CallbackEffectPatternFailure.OUTSIDE_WORKSPACE)
    if (segments.any { it.isEmpty() || it == "." }) return Refinement.Rejected(CallbackEffectPatternFailure.INVALID)
    return Refinement.Refined(segments)
}

private fun matchSegments(pattern: List<String>, path: List<String>): Boolean {
    if (pattern.isEmpty()) return path.isEmpty()
    val head = pattern.first()
    if (head == "**") return (0..path.size).any { skip -> matchSegments(pattern.drop(1), path.drop(skip)) }
    if (path.isEmpty() || !matchSegment(head, path.first())) return false
    return matchSegments(pattern.drop(1), path.drop(1))
}

private fun matchSegment(pattern: String, name: String): Boolean {
    if (pattern.isEmpty()) return name.isEmpty()
    return when (val head = pattern.first()) {
        '*' -> (0..name.length).any { skip -> matchSegment(pattern.drop(1), name.drop(skip)) }
        '?' -> name.isNotEmpty() && matchSegment(pattern.drop(1), name.drop(1))
        else -> name.isNotEmpty() && name.first() == head && matchSegment(pattern.drop(1), name.drop(1))
    }
}

private val GLOB_CHARACTERS = setOf('*', '?', '[', ']', '{', '}')
private val WINDOWS_ROOT = Regex("^[A-Za-z]:")
