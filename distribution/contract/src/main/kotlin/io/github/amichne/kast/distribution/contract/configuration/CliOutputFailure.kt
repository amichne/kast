package io.github.amichne.kast.distribution.contract.configuration

import kotlinx.serialization.Serializable

/** Why a JSON projection cannot be published exactly as jq produced it. */
@Serializable
enum class CliOutputFailure {
    OUTPUT_ENCODING_REJECTED,
    OUTPUT_LIMIT_EXCEEDED,
    OUTPUT_VALUE_LOSS,
}
