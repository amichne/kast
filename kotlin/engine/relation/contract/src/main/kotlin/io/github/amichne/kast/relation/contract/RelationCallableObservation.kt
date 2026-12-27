package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.fromCanonicalSignature
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

private const val MAX_SOURCELESS_MODULE_NAME_LENGTH = 512

enum class SourceLessCallableOrigin {
    SOURCE,
    SOURCE_MEMBER_GENERATED,
    LIBRARY,
    JAVA_SOURCE,
    JAVA_LIBRARY,
    SAM_CONSTRUCTOR,
    TYPEALIASED_CONSTRUCTOR,
    INTERSECTION_OVERRIDE,
    SUBSTITUTION_OVERRIDE,
    DELEGATED,
    JAVA_SYNTHETIC_PROPERTY,
    PROPERTY_BACKING_FIELD,
    PLUGIN,
    JS_DYNAMIC,
    NATIVE_FORWARD_DECLARATION,
}

enum class SourceLessCallableModuleKind {
    BUILTINS,
    LIBRARY,
}

enum class SourceLessCallableFailure {
    INVALID_MODULE_NAME,
    NOT_CALLABLE,
    UNSUPPORTED_ORIGIN,
}

@JvmInline
value class SourceLessCallableModuleName private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<SourceLessCallableModuleName, SourceLessCallableFailure> =
            if (raw.isBlank() || raw.length > MAX_SOURCELESS_MODULE_NAME_LENGTH || raw.any { it.isISOControl() })
                Refinement.Rejected(SourceLessCallableFailure.INVALID_MODULE_NAME)
            else Refinement.Refined(SourceLessCallableModuleName(raw))
    }
}

/** A resolved compiler symbol needs no fabricated source file or range to retain its identity. */
@ConsistentCopyVisibility
data class SourceLessCallable
private constructor(
    val signature: CanonicalCompilerSignature,
    val kind: CompilerSymbolKind,
    val compilerIdentity: CompilerSymbolIdentity,
    val origin: SourceLessCallableOrigin,
    val moduleKind: SourceLessCallableModuleKind,
    val moduleName: SourceLessCallableModuleName,
) {
    companion object {
        fun fromCompiler(
            signature: CanonicalCompilerSignature,
            kind: CompilerSymbolKind,
            origin: SourceLessCallableOrigin,
            moduleKind: SourceLessCallableModuleKind,
            moduleName: SourceLessCallableModuleName,
        ): Refinement<SourceLessCallable, SourceLessCallableFailure> =
            when {
                !signature.supportsSourceLessCallable(kind) ->
                    Refinement.Rejected(SourceLessCallableFailure.NOT_CALLABLE)
                moduleKind == SourceLessCallableModuleKind.LIBRARY &&
                    origin != SourceLessCallableOrigin.LIBRARY &&
                    origin != SourceLessCallableOrigin.JAVA_LIBRARY ->
                    Refinement.Rejected(SourceLessCallableFailure.UNSUPPORTED_ORIGIN)
                else ->
                    Refinement.Refined(
                        SourceLessCallable(
                            signature,
                            kind,
                            CompilerSymbolIdentity.fromCanonicalSignature(signature),
                            origin,
                            moduleKind,
                            moduleName,
                        )
                    )
            }
    }
}

private fun CanonicalCompilerSignature.supportsSourceLessCallable(kind: CompilerSymbolKind): Boolean =
    when (this) {
        is CanonicalCompilerSignature.Function ->
            kind == CompilerSymbolKind.FUNCTION || kind == CompilerSymbolKind.CONSTRUCTOR
        is CanonicalCompilerSignature.Property -> kind == CompilerSymbolKind.PROPERTY
        is CanonicalCompilerSignature.LocalFunction,
        is CanonicalCompilerSignature.LocalProperty -> false
        is CanonicalCompilerSignature.TypeAlias,
        is CanonicalCompilerSignature.ClassLike,
        is CanonicalCompilerSignature.EnumEntry,
        is CanonicalCompilerSignature.LocalClass,
        is CanonicalCompilerSignature.AnonymousObject -> false
    }

/** How a callers read proves that a named callable reference names its subject. */
enum class NamedReferenceSubject {
    /** The reference names the subject itself. */
    CALLABLE,

    /**
     * The reference names a constructor of the class subject. The native adapter confirmed from the compiler's resolved
     * constructor that its class is the subject, whatever name the reference uses, such as a typealias.
     */
    CONSTRUCTION,
}

enum class SourceLessCallableDisposition {
    BUILTIN_BOUNDARY,
    LIBRARY_POLICY_EXCLUDED,
    LIBRARY_SOURCE_UNAVAILABLE,
}

sealed interface RelationCallableTarget {
    data class DirectInvocations(val invocations: CompleteCallbackDirectInvocations) : RelationCallableTarget

    data class UnavailableSupply(val evidence: CallbackSupplyUnavailable) : RelationCallableTarget

    data class CallbackSupplies(val supplies: CompleteCallbackSupplies) : RelationCallableTarget

    data class UnavailableReference(val cause: CallbackInvocationFlowCause) : RelationCallableTarget

    data class NamedReference(
        val reference: NamedCallbackReference,
        val resultProjection: CallbackResultProjection,
        val subject: NamedReferenceSubject,
    ) : RelationCallableTarget

    data class ParameterInvocation(
        val parameter: CallbackParameterIdentity,
        val suppliers: CallbackSupplierInventoryEvidence,
        val invocation: CallbackParameterInvocation,
        val resultProjection: CallbackResultProjection,
    ) : RelationCallableTarget

    data class SourceLess(val callable: SourceLessCallable, val disposition: SourceLessCallableDisposition) :
        RelationCallableTarget
}

enum class RelationCallableObservationFailure {
    MEANING_MISMATCH,
    SUBJECT_MISMATCH,
    OCCURRENCE_OUTSIDE_BODY,
    BODY_OUTSIDE_LEXICAL_OWNER,
    PARAMETER_AUTHORITY_MISMATCH,
    BOUNDARY_POLICY_MISMATCH,
}

/** Symbolic callee and known compiler boundary evidence do not manufacture a named graph edge. */
@ConsistentCopyVisibility
data class RelationCallableObservation
private constructor(
    val subject: RelationEndpointFingerprint,
    val basis: SemanticReadAuthority,
    val requestedDomain: RelationSearchBoundary,
    val effectiveDomain: RelationScopeFingerprint,
    val meaning: RelationMeaning,
    val occurrence: RelationOccurrence,
    val lexicalOwner: CompilerGroundedSymbolEvidence,
    val body: RelationCallableBody,
    val target: RelationCallableTarget,
) : Comparable<RelationCallableObservation> {
    val retainedBytes: Long
        get() =
            (4096L + canonicalProjection().length * 4L).addBytes(
                when (val value = target) {
                    is RelationCallableTarget.DirectInvocations -> value.invocations.retainedBytes
                    is RelationCallableTarget.CallbackSupplies -> value.supplies.retainedBytes
                    is RelationCallableTarget.NamedReference -> value.reference.retainedBytes
                    is RelationCallableTarget.ParameterInvocation ->
                        value.invocation.retainedBytes.addBytes(
                            (value.suppliers as? CallbackSupplierInventoryEvidence.Exhaustive)?.inventory?.retainedBytes
                                ?: 0L
                        )
                    is RelationCallableTarget.UnavailableSupply,
                    is RelationCallableTarget.UnavailableReference,
                    is RelationCallableTarget.SourceLess -> 0L
                }
            )

    fun belongsTo(request: RelationRequest): Boolean =
        request.meaning == meaning &&
            subject == request.subject.fingerprint &&
            basis == request.subject.lease &&
            requestedDomain == request.boundary &&
            effectiveDomain == request.scopeFingerprint

    fun canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
        append(
            listOf(
                    subject.value,
                    effectiveDomain.value,
                    meaning.toString(),
                    occurrence.file.stableValue,
                    occurrence.range.toString(),
                    lexicalOwner.file.stableValue,
                    lexicalOwner.range.toString(),
                    lexicalOwner.name.value,
                    lexicalOwner.kind.name,
                    lexicalOwner.compilerIdentity.value,
                    lexicalOwner.signature.canonicalEncoding().value,
                    body.file.stableValue,
                    body.compilerIdentity.value,
                    body.range.toString(),
                    when (val value = body) {
                        is RelationCallableBody.Named ->
                            "NAMED:${value.evidence.name.value}:${value.evidence.signature.canonicalEncoding().value}"
                        is RelationCallableBody.Anonymous -> "ANONYMOUS:${value.signature.canonicalEncoding().value}"
                    },
                )
                .joinToString("\u0000")
        )
        append('\u0000').append(target.callableCanonicalProjection())
    }

    override fun compareTo(other: RelationCallableObservation): Int =
        canonicalProjection().compareTo(other.canonicalProjection())

    companion object {
        fun fromNativeBoundary(
            request: RelationRequest,
            occurrence: RelationOccurrence,
            lexicalOwner: CompilerGroundedSymbolEvidence,
            body: RelationCallableBody,
            target: RelationCallableTarget,
        ): Refinement<RelationCallableObservation, RelationCallableObservationFailure> {
            when (val admitted = admitCallableFrame(request, occurrence, lexicalOwner, body, target)) {
                is Refinement.Rejected -> return admitted
                is Refinement.Refined -> Unit
            }
            when (val admitted = RelationCallableTargetAdmission.admit(target, request, occurrence, body)) {
                is Refinement.Rejected -> return admitted
                is Refinement.Refined -> Unit
            }
            return Refinement.Refined(
                RelationCallableObservation(
                    request.subject.fingerprint,
                    request.subject.lease,
                    request.boundary,
                    request.scopeFingerprint,
                    request.meaning,
                    occurrence,
                    lexicalOwner,
                    body,
                    target,
                )
            )
        }
    }
}

private fun RelationCallableTarget.callableCanonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    when (val value = this@callableCanonicalProjection) {
        is RelationCallableTarget.DirectInvocations -> append(value.invocations.canonicalProjection())
        is RelationCallableTarget.CallbackSupplies -> append(value.supplies.canonicalProjection())
        is RelationCallableTarget.UnavailableSupply ->
            append("UNAVAILABLE_SUPPLY:${value.evidence.causes.sortedBy { it.ordinal }.joinToString { it.name }}")
        is RelationCallableTarget.UnavailableReference -> append("UNAVAILABLE_REFERENCE:${value.cause.name}")
        is RelationCallableTarget.NamedReference ->
            append(value.reference.canonicalProjection())
                .append('\u0000')
                .append(value.resultProjection.canonicalProjection())
                .append('\u0000')
                .append(value.subject.name)
        is RelationCallableTarget.ParameterInvocation -> {
            append("PARAMETER").append('\u0000')
            append(value.parameter.callable.compilerIdentity.value).append('\u0000')
            append(value.parameter.callable.file.stableValue).append('\u0000')
            append(value.parameter.callable.range.toString()).append('\u0000')
            append(value.parameter.callable.name.value).append('\u0000')
            append(value.parameter.callable.kind.name).append('\u0000')
            append(value.parameter.callable.signature.canonicalEncoding().value).append('\u0000')
            append(value.parameter.position.value.toString()).append('\u0000')
            append(value.parameter.parameter.file.stableValue).append('\u0000')
            append(value.parameter.parameter.range.toString()).append('\u0000')
            append(value.suppliers.canonicalProjection()).append('\u0000')
            append(value.invocation.canonicalProjection()).append('\u0000')
            append(value.resultProjection.canonicalProjection())
        }
        is RelationCallableTarget.SourceLess -> {
            append("SOURCE_LESS").append('\u0000')
            append(value.callable.compilerIdentity.value).append('\u0000')
            append(value.callable.kind.name).append('\u0000')
            append(value.callable.signature.canonicalEncoding().value).append('\u0000')
            append(value.callable.origin.name).append('\u0000')
            append(value.callable.moduleKind.name).append('\u0000')
            append(value.callable.moduleName.value).append('\u0000')
            append(value.disposition.name)
        }
    }
}

private fun admitCallableFrame(
    request: RelationRequest,
    occurrence: RelationOccurrence,
    lexicalOwner: CompilerGroundedSymbolEvidence,
    body: RelationCallableBody,
    target: RelationCallableTarget,
): Refinement<Unit, RelationCallableObservationFailure> =
    when {
        !request.meaning.admitsCallableTarget(target) ->
            Refinement.Rejected(RelationCallableObservationFailure.MEANING_MISMATCH)
        request.meaning == RelationMeaning.Callees && !request.namesLexicalOwner(lexicalOwner) ->
            Refinement.Rejected(RelationCallableObservationFailure.SUBJECT_MISMATCH)
        occurrence.file != body.file || !body.range.containsValueRange(occurrence.range) ->
            Refinement.Rejected(RelationCallableObservationFailure.OCCURRENCE_OUTSIDE_BODY)
        body.file != lexicalOwner.file || !lexicalOwner.range.containsValueRange(body.range) ->
            Refinement.Rejected(RelationCallableObservationFailure.BODY_OUTSIDE_LEXICAL_OWNER)
        else -> Refinement.Refined(Unit)
    }

private fun RelationMeaning.admitsCallableTarget(target: RelationCallableTarget): Boolean {
    if (this == RelationMeaning.Callees) return true
    return this == RelationMeaning.Callers &&
        (target is RelationCallableTarget.NamedReference || target is RelationCallableTarget.UnavailableReference)
}

private fun RelationRequest.namesLexicalOwner(owner: CompilerGroundedSymbolEvidence): Boolean =
    subject.file == owner.file && subject.range == owner.range && subject.compilerIdentity == owner.compilerIdentity
