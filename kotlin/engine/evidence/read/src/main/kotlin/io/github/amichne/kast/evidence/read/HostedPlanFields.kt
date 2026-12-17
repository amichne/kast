package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

/** Detached durable fields. The change owner supplies the evidence codec and rechecks the plan identity. */
@Serializable
class HostedPlanFields<E>(
    val schemaVersion: Int,
    val planId: String,
    val workspaceRoot: String,
    @Serializable(with = GenerationField.Codec::class) private val generation: GenerationField,
    val workspaceState: String,
    val sourcePath: String,
    val sourceContent: String,
    val sourceRootModule: String,
    val sourceRootBuildRoot: String,
    val sourceRootProjectPath: String,
    val sourceRootSourceSet: String,
    val sourceRootLocation: String,
    val scopeKind: String,
    val scopePrimary: String?,
    val scopeSecondary: String?,
    val scopeSourceKinds: String,
    val scopeGeneratedSources: String,
    val scopeLibraries: String?,
    val selectorStart: Int,
    val selectorEnd: Int,
    val selectorName: String,
    val selectorQualifiedIdentity: String?,
    val selectorKind: String,
    val selectorCompilerSignature: String,
    val selectorCompilerIdentity: String,
    val selectorFingerprint: String,
    val declaration: String,
    val expectedPackage: String,
    val expectedName: String,
    val expectedKind: String,
    val relationEvidenceSemantics: String,
    val evidence: E,
) {
    @EvidenceCodec
    fun readGeneration(root: NormalizedReadRoot): Refinement<EvidenceGeneration, PlanGenerationFailure> {
        if (root.spelling != workspaceRoot) return Refinement.Rejected(PlanGenerationFailure.MISMATCH)
        return when (val parsed = generation.admit()) {
            is Refinement.Refined -> parsed
            is Refinement.Rejected -> Refinement.Rejected(PlanGenerationFailure.INVALID_GENERATION)
        }
    }
}
