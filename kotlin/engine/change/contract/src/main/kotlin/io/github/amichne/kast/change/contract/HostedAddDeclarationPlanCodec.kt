@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.change.contract

import io.github.amichne.kast.evidence.read.GenerationField
import io.github.amichne.kast.evidence.read.HostedPlanFields
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeKind
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeSnapshot
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.symbol.contract.SymbolSelectorFingerprint
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.GradleSourceRootEvidence
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.SourceRoot
import io.github.amichne.kast.workspace.contract.SourceRootProvenance
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity
import java.nio.file.Path
import kotlinx.serialization.json.Json

enum class HostedAddDeclarationPlanDecodeFailure {
    MALFORMED_OR_TAMPERED
}

/** Canonical durable codec for the sole hosted change.plan variant. */
object HostedAddDeclarationPlanCodec {
    private const val SCHEMA_VERSION = 3
    private val fields = HostedPlanFields.serializer(DurableAddDeclarationPlanningEvidence.serializer())

    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = false
        prettyPrint = false
    }

    fun encode(plan: AddDeclarationChangePlan): String =
        json.encodeToString(
            fields,
            plan.document(),
        )

    fun decode(encoded: String): Refinement<AddDeclarationChangePlan, HostedAddDeclarationPlanDecodeFailure> {
        val document =
            runCatching {
                json.decodeFromString(fields, encoded)
            }
                .getOrNull() ?: return rejected()
        if (document.schemaVersion != SCHEMA_VERSION || json.encodeToString(fields, document) != encoded) {
            return rejected()
        }
        val root =
            CanonicalWorkspaceRoot.fromCanonicalPath(document.workspaceRoot.pathOrNull() ?: return rejected())
                .valueOrNull() ?: return rejected()
        val generation = document.readGeneration(root.readRoot).valueOrNull() ?: return rejected()
        val workspaceState = WorkspaceStateIdentity.parse(document.workspaceState).valueOrNull() ?: return rejected()
        val content = WorkspaceSourceContentHash.parse(document.sourceContent).valueOrNull() ?: return rejected()
        val sourceRoot =
            SourceRoot.admit(
                    GradleSourceRootEvidence(
                        document.sourceRootModule,
                        document.sourceRootBuildRoot,
                        document.sourceRootProjectPath,
                        document.sourceRootSourceSet,
                        document.sourceRootLocation,
                        SourceRootProvenance.Authored,
                    )
                )
                .valueOrNull() ?: return rejected()
        val sourcePath = document.sourcePath.pathOrNull() ?: return rejected()
        val file =
            when (
                val admitted =
                    SymbolDiscoveryFileIdentity.fromBoundary(
                        root,
                        sourcePath,
                        sourcePath.toUri().toString(),
                    )
            ) {
                is Refinement.Refined -> admitted.value as? SymbolDiscoveryFileIdentity.Workspace ?: return rejected()
                is Refinement.Rejected -> return rejected()
            }
        val scopeSnapshot =
            SymbolSearchScopeSnapshot(
                document.scopeKind.enumOrNull<SymbolSearchScopeKind>() ?: return rejected(),
                document.scopePrimary,
                document.scopeSecondary,
                document.scopeSourceKinds.enumOrNull<SymbolSourceKindPolicy>() ?: return rejected(),
                document.scopeGeneratedSources.enumOrNull<SymbolGeneratedSourcePolicy>() ?: return rejected(),
                document.scopeLibraries?.enumOrNull<SymbolLibraryPolicy>(),
            )
        val scope = SymbolSearchScope.restore(root, sourceRoot, scopeSnapshot).valueOrNull() ?: return rejected()
        val compilerIdentity =
            CompilerSymbolIdentity.parse(document.selectorCompilerIdentity).valueOrNull() ?: return rejected()
        val compilerSignature =
            CanonicalCompilerSignature.restoreCanonicalEncoding(document.selectorCompilerSignature).valueOrNull()
                ?: return rejected()
        val selectorEvidence =
            CompilerGroundedSymbolEvidence.restoreBoundary(
                    file,
                    document.selectorStart,
                    document.selectorEnd,
                    document.selectorName,
                    document.selectorQualifiedIdentity,
                    document.selectorKind.enumOrNull<CompilerSymbolKind>() ?: return rejected(),
                    compilerSignature,
                    compilerIdentity,
                )
                .valueOrNull() ?: return rejected()
        val selectorFingerprint =
            SymbolSelectorFingerprint.parse(document.selectorFingerprint).valueOrNull() ?: return rejected()
        val lease = SemanticReadLease(root, generation)
        val selector =
            SymbolSelector.restore(lease, scope, selectorEvidence, selectorFingerprint).valueOrNull()
                ?: return rejected()
        val target =
            EditableMutationTarget.restore(
                    lease,
                    workspaceState,
                    file,
                    content,
                    sourceRoot,
                    selector,
                )
                .valueOrNull() ?: return rejected()
        val declaration = AddDeclarationSourceText.parse(document.declaration).valueOrNull() ?: return rejected()
        val expectedDelta =
            ExpectedAddDeclarationDelta.admit(
                    document.expectedPackage,
                    document.expectedName,
                    document.expectedKind.enumOrNull<AddDeclarationKind>() ?: return rejected(),
                )
                .valueOrNull() ?: return rejected()
        val evidence =
            DurableAddDeclarationPlanningEvidence.restore(
                    document.evidence.relations,
                    document.evidence.traversals,
                    document.evidence.diagnostics,
                    document.evidence.fingerprint,
                    document.relationEvidenceSemantics.enumOrNull<StableRelationEvidenceSemantics>()
                        ?: return rejected(),
                )
                .valueOrNull() ?: return rejected()
        val planId = ChangePlanId.parse(document.planId).valueOrNull() ?: return rejected()
        return AddDeclarationChangePlan.restore(
            planId,
            target,
            declaration,
            evidence,
            expectedDelta,
        )
    }

    private fun AddDeclarationChangePlan.document(): HostedPlanFields<DurableAddDeclarationPlanningEvidence> {
        val scope = SymbolSearchScope.snapshot(target.selector.scope)
        val declaration =
            when (val edit = plannedEdits.single()) {
                is AddDeclarationPlannedEdit.InsertAfterDeclaration -> edit.declaration
                is AddDeclarationPlannedEdit.InsertIntoClassBody -> edit.declaration
            }
        val qualified =
            when (val identity = target.selector.qualifiedIdentity) {
                is io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity.Available -> identity.value
                io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity.Unavailable -> null
            }
        return HostedPlanFields(
            SCHEMA_VERSION,
            planId.value,
            priorLease.workspaceRoot.value,
            GenerationField.published(priorLease.generation),
            workspaceState.value,
            target.file.path.value,
            target.content.value,
            target.owner.module.value,
            target.owner.project.buildRoot.value,
            target.owner.project.projectPath.value,
            target.owner.sourceSet.value,
            target.sourceRoot.location.value,
            scope.kind.name,
            scope.primary,
            scope.secondary,
            scope.sourceKinds.name,
            scope.generatedSources.name,
            scope.libraries?.name,
            target.range.startInclusive,
            target.range.endExclusive,
            target.selector.name.value,
            qualified,
            target.selector.kind.name,
            target.selector.signature.canonicalEncoding().value,
            target.selector.compilerIdentity.value,
            target.selector.fingerprint.value,
            declaration.value,
            expectedSemanticDelta.packageName,
            expectedSemanticDelta.declarationName,
            expectedSemanticDelta.declarationKind.name,
            evidence.relationDigestSemantics.name,
            evidence,
        )
    }
}

private fun rejected(): Refinement.Rejected<HostedAddDeclarationPlanDecodeFailure> =
    Refinement.Rejected(HostedAddDeclarationPlanDecodeFailure.MALFORMED_OR_TAMPERED)

private fun String.pathOrNull(): Path? = runCatching { Path.of(this) }.getOrNull()

private inline fun <reified Value : Enum<Value>> String.enumOrNull(): Value? =
    enumValues<Value>().singleOrNull { it.name == this }

private fun <Value, Failure> Refinement<Value, Failure>.valueOrNull(): Value? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }
