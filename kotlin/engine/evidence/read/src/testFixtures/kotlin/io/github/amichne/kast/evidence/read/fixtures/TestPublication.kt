package io.github.amichne.kast.evidence.read.fixtures

import io.github.amichne.kast.evidence.read.CompleteFields
import io.github.amichne.kast.evidence.read.DecodedBasis
import io.github.amichne.kast.evidence.read.EvidenceCodec
import io.github.amichne.kast.evidence.read.PositiveGeneration
import io.github.amichne.kast.evidence.read.PositiveGenerationFailure
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.EvidenceGenerationFailure
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable private class Publication(val generation: Long, val result: Int)

private val response = CompleteFields.serializer(Int.serializer(), String.serializer())

/** Exercise the actual document decoder from outside the evidence compilation, including negative inputs. */
@OptIn(EvidenceCodec::class)
fun readTestGeneration(number: Long): Refinement<EvidenceGeneration, EvidenceGenerationFailure> {
    val document = Json.encodeToString(Publication.serializer(), Publication(number, 0))
    return when (val basis = Json.decodeFromString(response, document).readBasis()) {
        is DecodedBasis.Published -> Refinement.Refined(basis.generation)
        is DecodedBasis.InvalidGeneration -> Refinement.Rejected(basis.failure)
        is DecodedBasis.Live,
        DecodedBasis.ConflictingOrMissing -> error("Invalid published fixture")
    }
}

fun readTestPositiveGeneration(number: Long): Refinement<PositiveGeneration, PositiveGenerationFailure> =
    when (val admitted = readTestGeneration(number)) {
        is Refinement.Refined -> PositiveGeneration.from(admitted.value)
        is Refinement.Rejected -> Refinement.Rejected(PositiveGenerationFailure.NOT_POSITIVE)
    }

fun positiveTestGeneration(number: Long): PositiveGeneration =
    when (val admitted = readTestPositiveGeneration(number)) {
        is Refinement.Refined -> admitted.value
        is Refinement.Rejected -> error("Invalid positive publication in fixture: ${admitted.failure}")
    }
