@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadIdentity

private const val SELECTOR_HEX_RADIX = 16

/** Computes detached identity only; this function cannot create or restore a read capability. */
fun symbolSelectorFingerprint(
    identity: SemanticReadIdentity,
    scope: SymbolSearchScope,
    evidence: CompilerGroundedSymbolEvidence,
    constraints: SymbolDiscoveryConstraints,
): SymbolSelectorFingerprint {
    val canonical = CanonicalMaterial.build {
        utf8Field(identity.workspaceRoot.value)
        utf8Field(identity.revisionKey)
        scope.appendSelectorFields(this)
        constraints.fingerprintFields().forEach(::utf8Field)
        utf8Field(evidence.file.stableValue)
        utf8Field(evidence.range.startInclusive.toString())
        utf8Field(evidence.range.endExclusive.toString())
        utf8Field(evidence.name.value)
        utf8Field(evidence.kind.name)
        utf8Field(evidence.compilerIdentity.value)
        when (val overload = evidence.overload) {
            DeclarationOverload.Unstated -> Unit
            is DeclarationOverload.Stated -> utf8Field(overload.text)
            is DeclarationOverload.JavaErased -> {
                utf8Field("java-erased")
                utf8Field(overload.text)
            }
        }
    }
    val digest = canonical.sha256()
    val raw =
        digest.joinToString(separator = "") { byte ->
            (byte.toInt() and 0xff).toString(SELECTOR_HEX_RADIX).padStart(2, '0')
        }
    return when (val parsed = SymbolSelectorFingerprint.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("SHA-256 projection is a canonical selector fingerprint")
    }
}

private fun SymbolSearchScope.appendSelectorFields(target: CanonicalWriter) {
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
