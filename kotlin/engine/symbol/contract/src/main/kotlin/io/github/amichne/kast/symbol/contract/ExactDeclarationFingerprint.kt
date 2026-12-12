@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

private const val SHA_256_HEX_LENGTH = 64
private const val HEX_RADIX = 16

@JvmInline
value class ExactDeclarationFingerprint internal constructor(val value: String) {
    init {
        require(value.length == SHA_256_HEX_LENGTH && value.all(Char::isLowerCaseHexDigit))
    }
}

/**
 * Proof transition: SemanticReadAuthority + SymbolSearchScope + ExactDeclarationEvidence to
 * ExactDeclarationFingerprint.
 *
 * Establishes a deterministic SHA-256 identity over an unambiguous, length-prefixed encoding of the root, generation,
 * complete scope policy, and detached native declaration evidence. Raw bytes and digest text are created only inside
 * this contract-owned sealing boundary.
 */
internal fun exactDeclarationFingerprint(
    lease: SemanticReadAuthority,
    scope: SymbolSearchScope,
    evidence: ExactDeclarationEvidence,
    constraints: SymbolDiscoveryConstraints,
): ExactDeclarationFingerprint {
    val canonical = CanonicalMaterial.build {
        utf8Field(lease.workspaceRoot.value)
        utf8Field(lease.identity.revisionKey)
        scope.appendFingerprintFields(this)
        constraints.fingerprintFields().forEach(::utf8Field)
        when (val file = evidence.file) {
            is SymbolDiscoveryFileIdentity.Workspace -> {
                utf8Field("workspace-file")
                utf8Field(file.path.value)
            }
            is SymbolDiscoveryFileIdentity.External -> {
                utf8Field("external-file")
                utf8Field(file.url.value)
            }
        }
        utf8Field(evidence.range.startInclusive.toString())
        utf8Field(evidence.range.endExclusive.toString())
        utf8Field(evidence.name.value)
        when (val identity = evidence.qualifiedIdentity) {
            is ExactDeclarationQualifiedIdentity.Available -> {
                utf8Field("qualified")
                utf8Field(identity.value)
            }
            ExactDeclarationQualifiedIdentity.Unavailable -> utf8Field("qualified-unavailable")
        }
        utf8Field(evidence.runtimeType.value)
    }
    val digest = canonical.sha256()
    return ExactDeclarationFingerprint(
        digest.joinToString(separator = "") { byte ->
            (byte.toInt() and 0xff).toString(HEX_RADIX).padStart(2, '0')
        }
    )
}

private fun SymbolSearchScope.appendFingerprintFields(target: CanonicalWriter) {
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

private fun Char.isLowerCaseHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f'
