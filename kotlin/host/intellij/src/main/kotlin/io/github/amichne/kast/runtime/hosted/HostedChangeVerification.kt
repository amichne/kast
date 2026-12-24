package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.apply.LiveAppliedDurabilityState
import io.github.amichne.kast.change.apply.LiveAppliedSourceWrite
import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.contract.LiveReplaceBodyChangePlan
import io.github.amichne.kast.change.intellij.bindAddDeclarationVerifier
import io.github.amichne.kast.change.intellij.bindReplaceBodyVerifier
import io.github.amichne.kast.change.protocol.liveChangeEvidence
import io.github.amichne.kast.change.protocol.protocolPreview
import io.github.amichne.kast.change.verify.CompleteLiveReplaceBodyVerification
import io.github.amichne.kast.change.verify.LiveAddDeclarationReplay
import io.github.amichne.kast.change.verify.LiveAddDeclarationVerificationPorts
import io.github.amichne.kast.change.verify.LiveAddDeclarationVerificationReplay
import io.github.amichne.kast.change.verify.LiveChangeReceiptIssuance
import io.github.amichne.kast.change.verify.LiveReceiptEncoding
import io.github.amichne.kast.change.verify.LiveReceiptFailure
import io.github.amichne.kast.change.verify.ProjectedBodyVerification
import io.github.amichne.kast.change.verify.ReceiptCodec
import io.github.amichne.kast.change.verify.VerifiedLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.VerifiedLiveReplaceBodyReceipt
import io.github.amichne.kast.change.verify.confirm
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.query.protocol.CanonicalSelectorCodec
import io.github.amichne.kast.query.protocol.CanonicalSelectorEncoding
import io.github.amichne.kast.query.protocol.ExactSelectorIssuance
import io.github.amichne.kast.query.protocol.QueryReferenceTransport
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadDeadline
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadResult

/** Verification is part of apply completion and reacquires its own live read after the source effect. */
@Suppress("LongMethod") // Keep the post-write proof and receipt issuance in one ordered effect boundary.
internal suspend fun completeHostedApplication(
    project: Project,
    query: HostedQueryService,
    resources: HostedChangeResources,
    write: LiveAppliedSourceWrite,
    durability: LiveAppliedDurabilityState,
    limits: ReadLimits,
): HostedApplyOutcome {
    val plan = write.authority.plan
    val applied =
        when (durability) {
            is LiveAppliedDurabilityState.Recorded -> durability.recovery
            LiveAppliedDurabilityState.Pending,
            LiveAppliedDurabilityState.Rejected ->
                return recoveryRequired(plan, ChangeApplyRecoveryReason.DURABILITY_REJECTED)
        }
    return when (plan) {
        is LiveAddDeclarationChangePlan ->
            completeHostedAddDeclarationApplication(
                project,
                query,
                resources,
                write,
                applied,
                plan,
                limits,
            )
        is LiveReplaceBodyChangePlan ->
            completeHostedReplaceBodyApplication(
                project,
                query,
                resources,
                write,
                applied,
                plan,
                limits,
            )
    }
}

@Suppress("LongMethod") // Keep the ordered mutation phases at their existing owner.
@OptIn(ReceiptCodec::class)
private suspend fun completeHostedAddDeclarationApplication(
    project: Project,
    query: HostedQueryService,
    resources: HostedChangeResources,
    write: LiveAppliedSourceWrite,
    applied: io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery,
    plan: LiveAddDeclarationChangePlan,
    limits: ReadLimits,
): HostedApplyOutcome {
    val verification =
        when (
            val read =
                observeHostedChange(HostedChangeStage.VERIFICATION, plan.planId) {
                    retryPresemanticIndexing(
                        read = {
                            query.read(query.endpoint, plan.basis.observation.reference.workspaceRoot) { context ->
                                val services = HostedSemanticServices(project, context, QueryReferenceTransport.Inline)
                                when (
                                    val verified =
                                        bindAddDeclarationVerifier(project, context)
                                            .verify(plan, write.content, verificationReplay(context, services))
                                ) {
                                    is Refinement.Refined -> verified
                                    is Refinement.Rejected ->
                                        Refinement.Rejected(
                                            explainVerificationFailure(
                                                project,
                                                context,
                                                plan,
                                                verified.failure,
                                                services.diagnostics,
                                            )
                                        )
                                }
                            }
                        },
                        wait = {
                            observeHostedChange(HostedChangeStage.READINESS_WAIT, plan.planId) {
                                awaitHostedSmartMode(project)
                            }
                        },
                        deadline = HostedReadDeadline(limits, HostedReadClock::now),
                    )
                }
        ) {
            is HostedSemanticReadResult.Completed ->
                when (val verified = read.value) {
                    is Refinement.Refined -> verified.value
                    is Refinement.Rejected -> return withoutReceipt(plan, verified.failure)
                }
            is HostedSemanticReadResult.Rejected ->
                return unverified(plan, ChangeApplyUnverifiedReason.VERIFICATION_UNAVAILABLE)
        }
    val receipt =
        when (val admitted = VerifiedLiveAddDeclarationReceipt.admit(write, applied, verification)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return unverified(plan, ChangeApplyUnverifiedReason.RECEIPT_REJECTED)
        }
    return when (
        val issued =
            observeHostedChange(HostedChangeStage.RECEIPT_PERSISTENCE, plan.planId) {
                resources.receipts.issueReceipt(receipt).confirm(receipt.identity)
            }
    ) {
        is LiveChangeReceiptIssuance.Issued ->
            OperationOutcome.Complete(
                liveChangeEvidence(
                    CanonicalOperation.CHANGE_APPLY,
                    issued.receipt.after.reference,
                    ChangeApplyResult.Verified(
                        hostedProtocolText(LiveReceiptEncoding.identity(issued.receipt)),
                        plan.protocolPreview(),
                        receipt.historical.bindings.protocolBindings(),
                    ),
                )
            )
        is LiveChangeReceiptIssuance.Rejected ->
            unverified(plan, ChangeApplyUnverifiedReason.RECEIPT_PERSISTENCE_FAILED)
    }
}

@Suppress("LongMethod") // Keep post-write verification and receipt issuance in one ordered effect boundary.
@OptIn(ReceiptCodec::class)
private suspend fun completeHostedReplaceBodyApplication(
    project: Project,
    query: HostedQueryService,
    resources: HostedChangeResources,
    write: LiveAppliedSourceWrite,
    applied: io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery,
    plan: LiveReplaceBodyChangePlan,
    limits: ReadLimits,
): HostedApplyOutcome {
    val logger = Logger.getInstance(HostedChangeCoordinator::class.java)
    val verification =
        when (
            val read =
                observeHostedChange(HostedChangeStage.VERIFICATION, plan.planId) {
                    retryPresemanticIndexing(
                        read = {
                            query.read(query.endpoint, plan.basis.observation.reference.workspaceRoot) { context ->
                                verifyReplacedBody(project, context, plan, write)
                            }
                        },
                        wait = {
                            observeHostedChange(HostedChangeStage.READINESS_WAIT, plan.planId) {
                                awaitHostedSmartMode(project)
                            }
                        },
                        deadline = HostedReadDeadline(limits, HostedReadClock::now),
                    )
                }
        ) {
            is HostedSemanticReadResult.Completed ->
                when (val verified = read.value) {
                    is Refinement.Refined -> verified.value
                    is Refinement.Rejected -> {
                        logger.info(
                            "kast_replace_body_completion stage=VERIFICATION outcome=REJECTED " +
                                "reason=${verified.failure}"
                        )
                        return withoutReceipt(plan, verified.failure)
                    }
                }
            is HostedSemanticReadResult.Rejected -> {
                logger.info("kast_replace_body_completion stage=VERIFICATION outcome=UNAVAILABLE")
                return unverified(plan, ChangeApplyUnverifiedReason.VERIFICATION_UNAVAILABLE)
            }
        }
    val projection =
        when (
            val projected =
                ProjectedBodyVerification.project(verification.proof) { selector ->
                    when (val encoded = CanonicalSelectorCodec.encodeExact(selector)) {
                        is CanonicalSelectorEncoding.Encoded -> Refinement.Refined(encoded.token.value)
                        is CanonicalSelectorEncoding.Rejected ->
                            Refinement.Rejected(LiveReceiptFailure.COMPILER_EVIDENCE_MISMATCH)
                    }
                }
        ) {
            is Refinement.Refined -> projected.value
            is Refinement.Rejected -> {
                logger.info("kast_replace_body_completion stage=FRESH_REFERENCE outcome=REJECTED")
                return unverified(plan, ChangeApplyUnverifiedReason.RECEIPT_REJECTED)
            }
        }
    logger.info("kast_replace_body_completion stage=FRESH_REFERENCE outcome=COMPLETED")
    val receipt =
        when (val admitted = VerifiedLiveReplaceBodyReceipt.admit(write, applied, projection)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> {
                logger.info(
                    "kast_replace_body_completion stage=RECEIPT_ADMISSION outcome=REJECTED reason=${admitted.failure}"
                )
                return unverified(plan, ChangeApplyUnverifiedReason.RECEIPT_REJECTED)
            }
        }
    logger.info("kast_replace_body_completion stage=RECEIPT_ADMISSION outcome=COMPLETED")
    return when (
        val issued =
            observeHostedChange(HostedChangeStage.RECEIPT_PERSISTENCE, plan.planId) {
                resources.receipts.issueReceipt(receipt).confirm(receipt.identity)
            }
    ) {
        is LiveChangeReceiptIssuance.Issued -> {
            logger.info("kast_replace_body_completion stage=RECEIPT_ISSUANCE outcome=COMPLETED")
            OperationOutcome.Complete(
                liveChangeEvidence(
                    CanonicalOperation.CHANGE_APPLY,
                    issued.receipt.after.reference,
                    ChangeApplyResult.VerifiedBody(
                        hostedProtocolText(LiveReceiptEncoding.identity(issued.receipt)),
                        verification.reference,
                        plan.protocolPreview(),
                    ),
                )
            )
        }
        is LiveChangeReceiptIssuance.Rejected -> {
            logger.info("kast_replace_body_completion stage=RECEIPT_ISSUANCE outcome=REJECTED reason=${issued.failure}")
            unverified(plan, ChangeApplyUnverifiedReason.RECEIPT_PERSISTENCE_FAILED)
        }
    }
}

/** The durable receipt keeps the canonical token. The caller gets the short reference that all other answers use. */
private data class VerifiedBodyReplacement(
    val proof: CompleteLiveReplaceBodyVerification,
    val reference: ProtocolText,
)

private suspend fun verifyReplacedBody(
    project: Project,
    context: HostedSemanticReadContext,
    plan: LiveReplaceBodyChangePlan,
    write: LiveAppliedSourceWrite,
): Refinement<VerifiedBodyReplacement, HostedVerificationRejection> {
    val unavailable =
        Refinement.Rejected(
            HostedVerificationRejection.Unconfirmed(ChangeApplyUnverifiedReason.CURRENT_STATE_UNAVAILABLE)
        )
    val services =
        when (val admitted = admitHostedSemanticServices(project, context)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return unavailable
        }
    val proof =
        when (
            val verified = bindReplaceBodyVerifier(project, context).verify(plan, write.content, services.diagnostics)
        ) {
            is Refinement.Refined -> verified.value
            is Refinement.Rejected ->
                return Refinement.Rejected(
                    explainVerificationFailure(project, context, plan, verified.failure, services.diagnostics)
                )
        }
    return when (val issued = services.references.issueExact(proof.freshReference)) {
        is ExactSelectorIssuance.Issued -> Refinement.Refined(VerifiedBodyReplacement(proof, issued.selector))
        is ExactSelectorIssuance.Rejected -> unavailable
    }
}

private fun verificationReplay(
    context: HostedSemanticReadContext,
    services: HostedSemanticServices,
): LiveAddDeclarationReplay =
    LiveAddDeclarationVerificationReplay.bind(
        context.authority,
        LiveAddDeclarationVerificationPorts(
            relations = services.relations,
            bindingBudget = services.budgets.hostedRelationBudget,
            diagnostics = services.diagnostics,
        ),
    )
