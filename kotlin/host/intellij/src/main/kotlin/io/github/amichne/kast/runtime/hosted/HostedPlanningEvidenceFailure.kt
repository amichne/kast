package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitationReason
import io.github.amichne.kast.diagnostic.contract.DiagnosticReadRejection
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Bounded planning evidence, without source text, paths, or a fabricated planning continuation. */
@Serializable
internal sealed interface HostedPlanningEvidenceFailure {
    /** Evidence over a scope that holds unimported source could omit a use; [roots] start at the workspace. */
    @Serializable
    @SerialName("SOURCE_ROOTS_NOT_IMPORTED")
    data class SourceRootsNotImported(val roots: List<String>) : HostedPlanningEvidenceFailure

    @Serializable
    @SerialName("DIAGNOSTIC_REJECTED")
    data class DiagnosticRejected(
        @Serializable(with = PlanningDiagnosticRejectionSerializer::class) val cause: DiagnosticReadRejection
    ) : HostedPlanningEvidenceFailure

    @Serializable
    @SerialName("DIAGNOSTIC_INCOMPLETE")
    data class DiagnosticIncomplete(
        val limitations:
            Set<@Serializable(with = PlanningDiagnosticLimitationSerializer::class) DiagnosticLimitationReason>
    ) : HostedPlanningEvidenceFailure
}

internal fun UnimportedSourceRoots.planningFailure(): HostedPlanningEvidenceFailure =
    HostedPlanningEvidenceFailure.SourceRootsNotImported(roots.map { it.workspaceRelativeRoot.value })

internal fun DiagnosticCheckResult.planningEvidence():
    Refinement<DiagnosticCheckResult.Complete, HostedPlanningEvidenceFailure> =
    when (this) {
        is DiagnosticCheckResult.Complete -> Refinement.Refined(this)
        is DiagnosticCheckResult.SourceRootsNotImported -> Refinement.Rejected(roots.planningFailure())
        is DiagnosticCheckResult.Rejected ->
            Refinement.Rejected(HostedPlanningEvidenceFailure.DiagnosticRejected(reason))
        is DiagnosticCheckResult.Qualified ->
            Refinement.Rejected(
                HostedPlanningEvidenceFailure.DiagnosticIncomplete(coverage.limitations.map { it.reason }.toSet())
            )
    }

/** Serializes existing closed domain causes without introducing a second failure vocabulary. */
internal abstract class PlanningEnumSerializer<Value : Enum<Value>>(
    name: String,
    private val entries: List<Value>,
) : KSerializer<Value> {
    override val descriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Value) = encoder.encodeString(value.name)

    override fun deserialize(decoder: Decoder): Value {
        val name = decoder.decodeString()
        return entries.firstOrNull { it.name == name }
            ?: throw SerializationException("Unknown planning evidence cause")
    }
}

internal object PlanningDiagnosticRejectionSerializer :
    PlanningEnumSerializer<DiagnosticReadRejection>("PlanningDiagnosticRejection", DiagnosticReadRejection.entries)

internal object PlanningDiagnosticLimitationSerializer :
    PlanningEnumSerializer<DiagnosticLimitationReason>(
        "PlanningDiagnosticLimitation",
        DiagnosticLimitationReason.entries,
    )
