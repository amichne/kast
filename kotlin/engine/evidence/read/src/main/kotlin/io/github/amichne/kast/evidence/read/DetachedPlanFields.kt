package io.github.amichne.kast.evidence.read

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * The identity input and stored plan have the same canonical order. The stored plan prepends
 * its digest. Only the change contract can issue a plan, after revalidating every child.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DetachedPlanFields<Id : Any, Intent, Target, FileProof, Writes, Delta, Verification, Context, Evidence>(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val planId: Id? = null,
    val intent: Intent,
    @Serializable(with = GenerationField.Codec::class) val generation: GenerationField,
    val target: Target,
    val expectedFile: FileProof,
    val declaredWriteSet: Writes,
    val expectedSemanticDelta: Delta,
    val verification: Verification,
    val compilerContext: Context,
    val compilerEvidence: Evidence,
)

@Serializable
data class VerificationFields<Obligation>(
    @Serializable(with = GenerationField.Codec::class) val requiredGeneration: GenerationField,
    val obligations: List<Obligation>,
)

@Serializable
data class CompilerContextFields<Model, Classpath, ContextFile, Count>(
    @Serializable(with = GenerationField.Codec::class) val generation: GenerationField,
    val projectModelFingerprint: Model,
    val classpathFingerprint: Classpath,
    val contextFiles: List<ContextFile>,
    val outboundReferenceCount: Count,
)
