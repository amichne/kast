package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiUtilCore
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationEndpointResolutionFailure
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOwnershipUnavailableCause
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.relation.contract.RelationReferenceOccurrence
import io.github.amichne.kast.relation.contract.RelationReferenceOwnership
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress

/** Compiler target proof survives occurrence projection independently of declaration ownership. */
internal class IntellijReferenceOccurrenceEmitter(
    private val request: RelationRequest,
    private val subject: PsiNamedElement,
    private val projection: IntellijK2RelationProjection,
    private val collector: IntellijRelationCollector,
    private val provenance: (VirtualFile) -> OccurrenceProvenance,
    private val omit: (RelationLimitation, PsiElement, TextRange) -> Boolean,
) {
    fun confirm(reference: PsiReference, result: IntellijReferenceTargetResult): Boolean =
        when (result) {
            is IntellijReferenceTargetResult.Confirmed -> emitReference(reference, result.target, result.naming)
            IntellijReferenceTargetResult.Different -> collector.dismissProviderItem()
            IntellijReferenceTargetResult.Unresolved ->
                reference.anchor().let { omit(RelationLimitation.UNRESOLVED_TARGET, it.element, it.range) }
        }

    private fun emitReference(
        reference: PsiReference,
        target: io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget,
        naming: IntellijReferenceNaming,
    ): Boolean {
        val element = reference.element
        // The occurrence and each omission sample use the reference's own text; context and owner use its element.
        val anchor = reference.anchor()
        val nativeFile =
            PsiUtilCore.getVirtualFile(element)
                ?: return omit(RelationLimitation.UNSUPPORTED_ITEM, anchor.element, anchor.range)
        val detachedFile =
            when (val detached = projection.detach(nativeFile)) {
                is IntellijDetachedRelationFile.Found -> detached.identity
                IntellijDetachedRelationFile.Unsupported ->
                    return omit(RelationLimitation.UNSUPPORTED_ITEM, anchor.element, anchor.range)
            }
        val occurrence =
            when (
                val detached =
                    RelationOccurrence.fromBoundary(
                        detachedFile,
                        anchor.startOffset,
                        anchor.endOffset,
                    )
            ) {
                is Refinement.Refined -> detached.value
                is Refinement.Rejected -> return omit(RelationLimitation.UNSUPPORTED_ITEM, anchor.element, anchor.range)
            }
        val provenance =
            when (val classified = provenance(nativeFile)) {
                is OccurrenceProvenance.Found -> classified.provenance
                OccurrenceProvenance.Unsupported ->
                    return omit(RelationLimitation.UNSUPPORTED_ITEM, anchor.element, anchor.range)
            }
        val context = element.referenceContext().named(naming)
        val ownership = ownership(element, context)
        val confirmed =
            when (
                val result =
                    io.github.amichne.kast.relation.contract.RelationReferenceOccurrence.confirmed(
                        request = request,
                        target = target,
                        occurrence = occurrence,
                        context = context,
                        usage = reference.usage(target, context, subject),
                        ownership = ownership,
                        provenance = provenance,
                    )
            ) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return omit(RelationLimitation.UNSUPPORTED_ITEM, anchor.element, anchor.range)
            }
        return collector.acceptReference(confirmed)
    }

    private fun ownership(element: PsiElement, context: RelationReferenceContext): RelationReferenceOwnership =
        if (context.isFileScoped()) {
            RelationReferenceOwnership.FileScoped(context)
        } else
            when (val owner = element.nearestSupportedDeclaration(projection)) {
                is SupportedContainingDeclaration.Found -> declarationOwnership(owner.projection)
                SupportedContainingDeclaration.Unresolved ->
                    RelationReferenceOwnership.Unavailable(RelationOwnershipUnavailableCause.UNRESOLVED_DECLARATION)
                SupportedContainingDeclaration.Unsupported,
                is SupportedContainingDeclaration.Excluded ->
                    RelationReferenceOwnership.Unavailable(RelationOwnershipUnavailableCause.UNSUPPORTED_DECLARATION)
            }

    /**
     * Proof transition: `Projected -> RelationReferenceOwnership`.
     *
     * A qualified owner is declaration-owned. A local owner keeps its exact local identity and gains the nearest
     * containing declaration whose compiler address is qualified; without that proof the ownership is unavailable.
     */
    private fun declarationOwnership(
        owner: IntellijRelationDeclarationProjection.Projected
    ): RelationReferenceOwnership {
        val local =
            when (val endpoint = resolve(owner)) {
                is Refinement.Refined -> endpoint.value
                is Refinement.Rejected ->
                    return RelationReferenceOwnership.Unavailable(
                        RelationOwnershipUnavailableCause.UNSUPPORTED_DECLARATION
                    )
            }
        if (local.signature.declarationAddress !is CompilerDeclarationAddress.Local) {
            return when (val owned = RelationReferenceOwnership.DeclarationOwned.of(local)) {
                is Refinement.Refined -> owned.value
                is Refinement.Rejected ->
                    RelationReferenceOwnership.Unavailable(RelationOwnershipUnavailableCause.UNSUPPORTED_DECLARATION)
            }
        }
        val enclosing =
            owner.declaration.parent
                ?.supportedDeclarations(projection)
                .orEmpty()
                .mapNotNull { candidate ->
                    when (val endpoint = resolve(candidate)) {
                        is Refinement.Refined -> endpoint.value
                        is Refinement.Rejected -> null
                    }
                }
                .firstOrNull { it.signature.declarationAddress is CompilerDeclarationAddress.Qualified }
                ?: return RelationReferenceOwnership.Unavailable(
                    RelationOwnershipUnavailableCause.ENCLOSING_DECLARATION_UNAVAILABLE
                )
        return when (val owned = RelationReferenceOwnership.LocalDeclarationOwned.of(local, enclosing)) {
            is Refinement.Refined -> owned.value
            is Refinement.Rejected ->
                RelationReferenceOwnership.Unavailable(
                    RelationOwnershipUnavailableCause.ENCLOSING_DECLARATION_UNAVAILABLE
                )
        }
    }

    private fun resolve(
        declaration: IntellijRelationDeclarationProjection.Projected
    ): Refinement<RelationEndpoint.Resolved, RelationEndpointResolutionFailure> =
        RelationEndpoint.resolve(
            request.subject.lease,
            request.searchScope,
            declaration.evidence,
            request.searchConstraints,
        )
}
