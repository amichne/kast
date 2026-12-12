@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateName
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.symbol.contract.fingerprintFields
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadIdentity

private const val RELATION_ENDPOINT_FINGERPRINT_LENGTH = 64

enum class RelationEndpointFingerprintFailure {
    INVALID_SHA256
}

@JvmInline
value class RelationEndpointFingerprint private constructor(val value: String) {
    init {
        require(
            value.length == RELATION_ENDPOINT_FINGERPRINT_LENGTH &&
                value.all { character -> character in '0'..'9' || character in 'a'..'f' }
        )
    }

    companion object {
        fun parse(raw: String): Refinement<RelationEndpointFingerprint, RelationEndpointFingerprintFailure> =
            if (
                raw.length == RELATION_ENDPOINT_FINGERPRINT_LENGTH &&
                    raw.all { character -> character in '0'..'9' || character in 'a'..'f' }
            ) {
                Refinement.Refined(RelationEndpointFingerprint(raw))
            } else {
                Refinement.Rejected(RelationEndpointFingerprintFailure.INVALID_SHA256)
            }

        internal fun established(raw: String): RelationEndpointFingerprint = RelationEndpointFingerprint(raw)
    }
}

enum class RelationEndpointResolutionFailure {
    FILE_OUTSIDE_EXACT_SCOPE
}

/** Exact compiler-grounded endpoint detached from every live IntelliJ and K2 object. */
sealed interface RelationEndpoint {
    val lease: SemanticReadAuthority
    val scope: SymbolSearchScope
    val constraints: SymbolDiscoveryConstraints
    val file: SymbolDiscoveryFileIdentity
    val range: ExactDeclarationTextRange
    val name: SymbolDiscoveryCandidateName
    val qualifiedIdentity: ExactDeclarationQualifiedIdentity
    val kind: CompilerSymbolKind
    val signature: CanonicalCompilerSignature
    val compilerIdentity: CompilerSymbolIdentity
    val fingerprint: RelationEndpointFingerprint
    val valueIdentity: ValueDeclarationIdentity

    @ConsistentCopyVisibility
    data class Subject internal constructor(val selector: SymbolSelector) : RelationEndpoint {
        override val lease: SemanticReadAuthority = selector.lease
        override val scope: SymbolSearchScope = selector.scope
        override val constraints: SymbolDiscoveryConstraints = selector.constraints
        override val file: SymbolDiscoveryFileIdentity = selector.file
        override val range: ExactDeclarationTextRange = selector.range
        override val name: SymbolDiscoveryCandidateName = selector.name
        override val qualifiedIdentity: ExactDeclarationQualifiedIdentity = selector.qualifiedIdentity
        override val kind: CompilerSymbolKind = selector.kind
        override val signature: CanonicalCompilerSignature = selector.signature
        override val compilerIdentity: CompilerSymbolIdentity = SymbolDescription.from(selector).compilerIdentity
        override val fingerprint: RelationEndpointFingerprint =
            RelationEndpointFingerprint.established(selector.fingerprint.value)
        override val valueIdentity = ValueDeclarationIdentity(compilerIdentity, file, range)
    }

    @ConsistentCopyVisibility
    data class Resolved
    private constructor(
        override val lease: SemanticReadAuthority,
        override val scope: SymbolSearchScope,
        override val constraints: SymbolDiscoveryConstraints,
        val evidence: CompilerGroundedSymbolEvidence,
        override val fingerprint: RelationEndpointFingerprint,
    ) : RelationEndpoint {
        override val file: SymbolDiscoveryFileIdentity = evidence.file
        override val range: ExactDeclarationTextRange = evidence.range
        override val name: SymbolDiscoveryCandidateName = evidence.name
        override val qualifiedIdentity: ExactDeclarationQualifiedIdentity = evidence.qualifiedIdentity
        override val kind: CompilerSymbolKind = evidence.kind
        override val signature: CanonicalCompilerSignature = evidence.signature
        override val compilerIdentity: CompilerSymbolIdentity = evidence.compilerIdentity
        override val valueIdentity = ValueDeclarationIdentity(compilerIdentity, file, range)

        /**
         * Proof transition: `RelationEndpoint.Resolved -> SymbolSelector`.
         *
         * Issues the reusable selector for this endpoint. The endpoint keeps its destination scope, which may include
         * generated source; the selector keeps that scope under the subject rule, so a later subject, describe, or
         * source read admits it like a discovery-issued selector.
         */
        fun selector(): SymbolSelector = SymbolSelector.issue(lease, scope.subjectScope(), evidence, constraints)

        companion object {
            internal fun create(
                lease: SemanticReadAuthority,
                scope: SymbolSearchScope,
                evidence: CompilerGroundedSymbolEvidence,
                constraints: SymbolDiscoveryConstraints,
            ): Resolved =
                Resolved(
                    lease,
                    scope,
                    constraints,
                    evidence,
                    relationEndpointFingerprint(lease, scope, evidence, constraints),
                )
        }
    }

    companion object {
        /**
         * Proof transition: `SymbolSelector -> RelationEndpoint.Subject`.
         *
         * Preserves the selector's exact compiler-grounded root, authority, scope, declaration, and opaque identity
         * without extracting a primitive subject.
         */
        fun subject(selector: SymbolSelector): Subject = Subject(selector)

        /**
         * Proof transition: `(SemanticReadAuthority, SymbolSearchScope, CompilerGroundedSymbolEvidence) ->
         * Refinement<RelationEndpoint.Resolved, RelationEndpointResolutionFailure>`.
         *
         * Establishes a detached compiler-grounded endpoint bound to the subject lease and scope.
         * [RelationEndpointResolutionFailure] is the closed expected failure. Raw PSI/K2 values may enter only through
         * compiler evidence at the request-local native adapter boundary.
         */
        fun resolve(
            lease: SemanticReadAuthority,
            scope: SymbolSearchScope,
            evidence: CompilerGroundedSymbolEvidence,
            constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
        ): Refinement<Resolved, RelationEndpointResolutionFailure> {
            if (scope is SymbolSearchScope.ExactFile && evidence.file.stableValue != scope.file.value) {
                return Refinement.Rejected(RelationEndpointResolutionFailure.FILE_OUTSIDE_EXACT_SCOPE)
            }
            return Refinement.Refined(Resolved.create(lease, scope, evidence, constraints))
        }
    }
}

enum class RelationEndpointRevalidationFailure {
    DECLARATION_MOVED_OR_CHANGED
}

/** Proof that current compiler evidence is identical to one exact relation endpoint. */
class RevalidatedRelationEndpoint private constructor(val endpoint: RelationEndpoint) {
    companion object {
        /**
         * Proof transition: `(RelationEndpoint, CompilerGroundedSymbolEvidence) -> Refinement<
         * RevalidatedRelationEndpoint, RelationEndpointRevalidationFailure>`.
         *
         * Establishes identical detached file, range, name, qualified identity, kind, and compiler identity under the
         * endpoint's retained root, authority, and scope. [RelationEndpointRevalidationFailure] is the closed expected
         * failure. Raw compiler evidence may enter only from the request-local native relation adapter.
         */
        fun validate(
            endpoint: RelationEndpoint,
            evidence: CompilerGroundedSymbolEvidence,
        ): Refinement<RevalidatedRelationEndpoint, RelationEndpointRevalidationFailure> =
            if (
                endpoint.file == evidence.file &&
                    endpoint.range == evidence.range &&
                    endpoint.name == evidence.name &&
                    endpoint.qualifiedIdentity == evidence.qualifiedIdentity &&
                    endpoint.kind == evidence.kind &&
                    endpoint.signature == evidence.signature &&
                    endpoint.compilerIdentity == evidence.compilerIdentity
            ) {
                Refinement.Refined(RevalidatedRelationEndpoint(endpoint))
            } else {
                Refinement.Rejected(RelationEndpointRevalidationFailure.DECLARATION_MOVED_OR_CHANGED)
            }
    }
}

/** Compiler authority plus source-root provenance for one exact occurrence. */
enum class RelationProvenance {
    K2_AUTHORED_SOURCE,
    K2_GENERATED_SOURCE,
    K2_PROJECT_LIBRARY,
}

/** Coverage of the individual edge, distinct from enumeration coverage of a result page. */
enum class RelationFactCoverage {
    EXACT_COMPILER_CONFIRMED
}

enum class RelationFactFailure {
    ENDPOINT_LEASE_MISMATCH,
    ENDPOINT_SCOPE_MISMATCH,
    SUBJECT_ORIENTATION_MISMATCH,
    INVOCATION_SCOPE_MISMATCH,
    ATTRIBUTION_MEANING_MISMATCH,
}

@ConsistentCopyVisibility
data class RelationFact
private constructor(
    val subject: RelationEndpoint,
    val meaning: RelationMeaning,
    val source: RelationEndpoint,
    val target: RelationEndpoint,
    val occurrence: RelationOccurrence,
    val authority: SemanticReadIdentity,
    val provenance: RelationProvenance,
    val coverage: RelationFactCoverage,
    val producer: RelationProducer,
    val attribution: RelationCallerAttribution,
) : Comparable<RelationFact> {
    override fun compareTo(other: RelationFact): Int = RELATION_FACT_ORDER.compare(this, other)

    fun canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
        utf8Field(meaning.canonicalOrder().toString())
        utf8Field(source.fingerprint.value)
        utf8Field(target.fingerprint.value)
        utf8Field(occurrence.file.stableValue)
        utf8Field(occurrence.range.startInclusive.toString())
        utf8Field(occurrence.range.endExclusive.toString())
        utf8Field(authority.revisionKey)
        utf8Field(provenance.name)
        utf8Field(coverage.name)
        when (producer) {
            RelationProducer.Unassessed,
            RelationProducer.NotInvocation -> Unit
            is RelationProducer.Seedable -> {
                utf8Field(producer.invocation.startInclusive.toString())
                utf8Field(producer.invocation.endExclusive.toString())
                producer.constructor?.let { constructor -> utf8Field(constructor.fingerprint.value) }
                producer.owner?.let { owner -> utf8Field(owner.fingerprint.value) }
            }
            is RelationProducer.Unseedable -> utf8Field(producer.reason.name)
        }
        attribution.canonicalFields().forEach(::utf8Field)
    }

    companion object {
        /**
         * Proof transition: `(RelationRequest, RelationEndpoint, RelationEndpoint, RelationOccurrence,
         * RelationProvenance) -> Refinement<RelationFact, RelationFactFailure>`.
         *
         * Establishes one exact compiler-confirmed edge with closed orientation, subject lease and scope, exact
         * occurrence, authority, provenance, and caller attribution. Only a caller fact can carry a callback
         * attribution. [RelationFactFailure] is the closed expected failure. Native values may enter only through
         * already-detached endpoints and occurrence evidence.
         */
        fun create(
            request: RelationRequest,
            source: RelationEndpoint,
            target: RelationEndpoint,
            occurrence: RelationOccurrence,
            provenance: RelationProvenance,
            producer: RelationProducer = RelationProducer.Unassessed,
            attribution: RelationCallerAttribution = RelationCallerAttribution.Lexical,
        ): Refinement<RelationFact, RelationFactFailure> {
            if (source.lease != request.subject.lease || target.lease != request.subject.lease) {
                return Refinement.Rejected(RelationFactFailure.ENDPOINT_LEASE_MISMATCH)
            }
            if (!request.admitsEndpoint(source) || !request.admitsEndpoint(target)) {
                return Refinement.Rejected(RelationFactFailure.ENDPOINT_SCOPE_MISMATCH)
            }
            if (!attribution.admittedBy(request))
                return Refinement.Rejected(RelationFactFailure.ATTRIBUTION_MEANING_MISMATCH)
            if (!producer.admittedBy(request, source, target, occurrence, attribution))
                return Refinement.Rejected(RelationFactFailure.INVOCATION_SCOPE_MISMATCH)
            val oriented =
                when (request.meaning) {
                    RelationMeaning.Callees -> source === request.subject
                    RelationMeaning.References,
                    RelationMeaning.Callers,
                    RelationMeaning.Implementations,
                    RelationMeaning.Inheritors,
                    RelationMeaning.Overrides,
                    RelationMeaning.Supers,
                    RelationMeaning.TypeUses -> target === request.subject
                }
            if (!oriented) {
                return Refinement.Rejected(RelationFactFailure.SUBJECT_ORIENTATION_MISMATCH)
            }
            return Refinement.Refined(
                RelationFact(
                    subject = request.subject,
                    meaning = request.meaning,
                    source = source,
                    target = target,
                    occurrence = occurrence,
                    authority = request.subject.lease.identity,
                    provenance = provenance,
                    coverage = RelationFactCoverage.EXACT_COMPILER_CONFIRMED,
                    producer = producer,
                    attribution = attribution,
                )
            )
        }

        private val RELATION_FACT_ORDER =
            compareBy<RelationFact>(
                { it.meaning.canonicalOrder() },
                { it.source.fingerprint.value },
                { it.target.fingerprint.value },
                { it.occurrence.file.stableValue },
                { it.occurrence.range.startInclusive },
                { it.occurrence.range.endExclusive },
                { it.attribution.canonicalFields().joinToString("\u0000") },
            )
    }
}

private fun relationEndpointFingerprint(
    lease: SemanticReadAuthority,
    scope: SymbolSearchScope,
    evidence: CompilerGroundedSymbolEvidence,
    constraints: SymbolDiscoveryConstraints,
): RelationEndpointFingerprint {
    val canonical = CanonicalMaterial.build {
        utf8Field(lease.workspaceRoot.value)
        utf8Field(lease.identity.revisionKey)
        scope.appendEndpointFields(this)
        constraints.fingerprintFields().forEach(::utf8Field)
        utf8Field(evidence.file.stableValue)
        utf8Field(evidence.range.startInclusive.toString())
        utf8Field(evidence.range.endExclusive.toString())
        utf8Field(evidence.name.value)
        utf8Field(evidence.kind.name)
        utf8Field(evidence.compilerIdentity.value)
    }
    val digest = canonical.sha256()
    return RelationEndpointFingerprint.established(
        digest.joinToString(separator = "") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    )
}

private fun SymbolSearchScope.appendEndpointFields(target: CanonicalWriter) {
    when (this) {
        is SymbolSearchScope.ExactFile -> {
            target.utf8Field("exact-file")
            target.utf8Field(file.value)
        }
        is SymbolSearchScope.Module -> {
            target.utf8Field("module")
            target.utf8Field(module.value)
        }
        is SymbolSearchScope.SourceSet -> {
            target.utf8Field("source-set")
            target.utf8Field(project.buildRoot.value)
            target.utf8Field(project.projectPath.value)
            target.utf8Field(sourceSet.value)
        }
        is SymbolSearchScope.GradleProject -> {
            target.utf8Field("gradle-project")
            target.utf8Field(project.buildRoot.value)
            target.utf8Field(project.projectPath.value)
        }
        is SymbolSearchScope.Workspace -> {
            target.utf8Field("workspace")
            target.utf8Field(libraries.name)
        }
    }
    target.utf8Field(sourceKinds.name)
    target.utf8Field(generatedSources.name)
}
