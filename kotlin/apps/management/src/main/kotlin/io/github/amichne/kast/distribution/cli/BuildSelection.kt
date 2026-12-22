package io.github.amichne.kast.distribution.cli

import kotlinx.serialization.Serializable

@Serializable
internal enum class BuildSelectionFailure {
    SELECTOR_INVALID,
    CATALOG_UNAVAILABLE,
    ARTIFACT_INVALID,
}

internal sealed interface SelectionAdmission<out Value> {
    data class Admitted<Value>(val value: Value) : SelectionAdmission<Value>

    data class Rejected(val reason: BuildSelectionFailure) : SelectionAdmission<Nothing>
}

@Serializable
internal class StableVersion private constructor(val value: String) {
    init {
        require(PATTERN.matches(value))
    }

    override fun equals(other: Any?): Boolean = other is StableVersion && value == other.value

    override fun hashCode(): Int = value.hashCode()

    companion object {
        private val PATTERN = Regex("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")

        fun parse(raw: String): SelectionAdmission<StableVersion> =
            if (raw.length <= MAX_VERSION_LENGTH && PATTERN.matches(raw))
                SelectionAdmission.Admitted(StableVersion(raw))
            else SelectionAdmission.Rejected(BuildSelectionFailure.SELECTOR_INVALID)
    }
}

private const val MAX_VERSION_LENGTH = 64
