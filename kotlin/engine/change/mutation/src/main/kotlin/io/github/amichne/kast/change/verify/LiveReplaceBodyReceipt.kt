package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.apply.LiveAppliedSourceWrite
import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.contract.LiveChangeBasis
import io.github.amichne.kast.change.contract.LiveReplaceBodyChangePlan
import io.github.amichne.kast.change.contract.LiveReplaceBodyPlanCodec
import io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.IdeReadContentView
import io.github.amichne.kast.workspace.contract.IdeReadEpochRevision
import io.github.amichne.kast.workspace.contract.IdeReadHostLifetime
import io.github.amichne.kast.workspace.contract.LiveSemanticReadReference
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only a durable write and complete post-write verification can issue this receipt. */
class VerifiedLiveReplaceBodyReceipt private constructor(val historical: HistoricalLiveReplaceBodyReceipt) {
    val identity: ChangeReceiptIdentity
        get() = historical.identity

    companion object {
        @Suppress("ComplexCondition", "CyclomaticComplexMethod", "LongMethod")
        // The receipt is issued only after all write, recovery, and verification identities agree.
        fun admit(
            write: LiveAppliedSourceWrite,
            recovery: AppliedAddDeclarationRecovery,
            projection: ProjectedBodyVerification,
        ): Refinement<VerifiedLiveReplaceBodyReceipt, LiveReceiptFailure> {
            val verification = projection.verification
            val authority = write.authority
            val plan =
                authority.plan as? LiveReplaceBodyChangePlan
                    ?: return Refinement.Rejected(LiveReceiptFailure.PLAN_MISMATCH)
            if (LiveReplaceBodyPlanCodec.encode(plan) != LiveReplaceBodyPlanCodec.encode(verification.plan))
                return Refinement.Rejected(LiveReceiptFailure.PLAN_MISMATCH)
            if (write.content != plan.expectedPostimage || verification.postimage != write.content)
                return Refinement.Rejected(LiveReceiptFailure.SOURCE_POSTIMAGE_MISMATCH)
            when (val checked = validateRecoveryBinding(authority, recovery)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return checked
            }
            if (
                verification.freshReference.file != plan.target.file ||
                    verification.freshReference.lease.workspaceRoot != plan.basis.observation.reference.workspaceRoot
            )
                return Refinement.Rejected(LiveReceiptFailure.COMPILER_EVIDENCE_MISMATCH)
            val execution = HistoricalLiveExecution.LocalEndpointOperation.fromAuthority(authority)
            val history =
                when (val result = historicalRecovery(recovery)) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return result
                }
            return when (
                val restored =
                    HistoricalLiveReplaceBodyReceipt.restore(
                        plan = plan,
                        result =
                            HistoricalBodyResult(verification.resulting, verification.postimage, projection.reference),
                        execution = execution,
                        recovery = history,
                    )
            ) {
                is Refinement.Refined -> Refinement.Refined(VerifiedLiveReplaceBodyReceipt(restored.value))
                is Refinement.Rejected -> restored
            }
        }
    }
}

/** The encoded identity covers the exact plan, resulting read, fresh token, and durable recovery chain. */
@OptIn(ReceiptCodec::class)
object LiveReplaceBodyReceiptCodec {
    const val VERSION = 2
    private const val KIND = "LIVE_REPLACE_BODY_RECEIPT"
    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = false
    }

    fun version(receipt: HistoricalLiveReplaceBodyReceipt): Int =
        when (receipt.execution) {
            is HistoricalLiveApproval -> 1
            is HistoricalLiveExecution.LocalEndpointOperation -> VERSION
        }

    @ReceiptCodec
    fun encode(receipt: HistoricalLiveReplaceBodyReceipt): String =
        when (val execution = receipt.execution) {
            is HistoricalLiveApproval ->
                json.encodeToString(BodyReceiptDocument(receipt.identity.spelling(), legacyContent(receipt, execution)))
            is HistoricalLiveExecution.LocalEndpointOperation ->
                json.encodeToString(BodyReceiptDocumentV2(receipt.identity.spelling(), content(receipt, execution)))
        }

    @Suppress(
        "CyclomaticComplexMethod",
        "LongMethod",
    ) // Restore every persisted proof before checking canonical identity.
    @ReceiptCodec
    fun decode(
        paths: MutationPathSyntax,
        encoded: String,
    ): Refinement<HistoricalLiveReplaceBodyReceipt, LiveReceiptFailure> {
        val version =
            try {
                LiveReceiptVersionDocument.versionOf(encoded)
            } catch (_: SerializationException) {
                return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
            } catch (_: IllegalArgumentException) {
                return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
            }
        return try {
            when (version) {
                1 -> {
                    val document = json.decodeFromString<BodyReceiptDocument>(encoded)
                    decodeContent(encoded, document.identity, document.content) {
                        decodeReceiptApproval(document.content.approval)
                    }
                }
                VERSION -> {
                    val document = json.decodeFromString<BodyReceiptDocumentV2>(encoded)
                    decodeContent(encoded, document.identity, document.content) { plan ->
                        decodeReceiptExecution(paths, document.content.execution, plan)
                    }
                }
                else -> Refinement.Rejected(LiveReceiptFailure.VERSION_UNSUPPORTED)
            }
        } catch (_: SerializationException) {
            Refinement.Rejected(LiveReceiptFailure.MALFORMED)
        } catch (_: IllegalArgumentException) {
            Refinement.Rejected(LiveReceiptFailure.MALFORMED)
        }
    }

    private fun decodeContent(
        encoded: String,
        identity: String,
        content: BodyReceiptFacts,
        decodeExecution: (LiveReplaceBodyChangePlan) -> Refinement<HistoricalLiveExecution, LiveReceiptFailure>,
    ): Refinement<HistoricalLiveReplaceBodyReceipt, LiveReceiptFailure> {
        if (content.kind != KIND) return Refinement.Rejected(LiveReceiptFailure.VERSION_UNSUPPORTED)
        val plan =
            when (val result = LiveReplaceBodyPlanCodec.decode(content.plan)) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return Refinement.Rejected(LiveReceiptFailure.PLAN_MISMATCH)
            }
        if (content.diagnosticScope != plan.verificationScope.file.path.value)
            return Refinement.Rejected(LiveReceiptFailure.VERIFICATION_EVIDENCE_INCOMPLETE)
        val after =
            decodeAfter(plan, content.after) ?: return Refinement.Rejected(LiveReceiptFailure.RESULTING_BASIS_MISMATCH)
        val postimage =
            (WorkspaceSourceContentHash.parse(content.postimage) as? Refinement.Refined)?.value
                ?: return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
        val reference =
            (BodyExactReference.decode(content.freshReference) as? Refinement.Refined)?.value
                ?: return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
        val execution =
            when (val result = decodeExecution(plan)) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return result
            }
        val recovery =
            when (val result = decodeReceiptRecovery(content.recovery)) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return result
            }
        val receipt =
            when (
                val result =
                    HistoricalLiveReplaceBodyReceipt.restore(
                        plan = plan,
                        result = HistoricalBodyResult(after, postimage, reference),
                        execution = execution,
                        recovery = recovery,
                    )
            ) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return result
            }
        return if (receipt.identity.spelling() == identity && encode(receipt) == encoded) Refinement.Refined(receipt)
        else Refinement.Rejected(LiveReceiptFailure.IDENTITY_MISMATCH)
    }

    internal fun identity(receipt: HistoricalLiveReplaceBodyReceipt): ChangeReceiptIdentity {
        val canonical =
            when (val execution = receipt.execution) {
                is HistoricalLiveApproval -> json.encodeToString(legacyContent(receipt, execution))
                is HistoricalLiveExecution.LocalEndpointOperation -> json.encodeToString(content(receipt, execution))
            }
        return ChangeReceiptIdentity.fromContent(canonical)
    }

    private fun legacyContent(
        receipt: HistoricalLiveReplaceBodyReceipt,
        approval: HistoricalLiveApproval,
    ): BodyReceiptContent =
        BodyReceiptContent(
            version = 1,
            kind = KIND,
            plan = LiveReplaceBodyPlanCodec.encode(receipt.plan),
            after =
                BodyReceiptAfter(
                    owner = receipt.after.reference.host.value.toString(),
                    epoch = receipt.after.reference.epoch.value,
                    contentView = receipt.after.reference.contentView.name,
                    version = receipt.after.reference.version,
                ),
            postimage = receipt.postimage.value,
            freshReference = receipt.freshReference.spelling(),
            diagnosticScope = receipt.plan.verificationScope.file.path.value,
            approval =
                LiveReceiptApproval(
                    thread = approval.thread,
                    turn = approval.turn,
                    call = approval.call,
                    challenge = approval.challenge.spelling(),
                ),
            recovery =
                LiveReceiptRecovery(
                    receipt.recovery.binding.value,
                    receipt.recovery.preparedDigest.spelling(),
                    receipt.recovery.appliedDigest.spelling(),
                ),
        )

    private fun content(
        receipt: HistoricalLiveReplaceBodyReceipt,
        execution: HistoricalLiveExecution.LocalEndpointOperation,
    ): BodyReceiptContentV2 =
        BodyReceiptContentV2(
            version = VERSION,
            kind = KIND,
            plan = LiveReplaceBodyPlanCodec.encode(receipt.plan),
            after =
                BodyReceiptAfter(
                    owner = receipt.after.reference.host.value.toString(),
                    epoch = receipt.after.reference.epoch.value,
                    contentView = receipt.after.reference.contentView.name,
                    version = receipt.after.reference.version,
                ),
            postimage = receipt.postimage.value,
            freshReference = receipt.freshReference.spelling(),
            diagnosticScope = receipt.plan.verificationScope.file.path.value,
            execution = execution.document(),
            recovery =
                LiveReceiptRecovery(
                    receipt.recovery.binding.value,
                    receipt.recovery.preparedDigest.spelling(),
                    receipt.recovery.appliedDigest.spelling(),
                ),
        )

    private fun decodeAfter(plan: LiveReplaceBodyChangePlan, encoded: BodyReceiptAfter): LiveChangeBasis? {
        val owner =
            try {
                UUID.fromString(encoded.owner)
            } catch (_: IllegalArgumentException) {
                return null
            }
        if (owner.toString() != encoded.owner) return null
        val epoch = (IdeReadEpochRevision.parse(encoded.epoch) as? Refinement.Refined)?.value ?: return null
        val view = IdeReadContentView.entries.singleOrNull { it.name == encoded.contentView } ?: return null
        val original = plan.basis.observation
        val reference =
            LiveSemanticReadReference(
                workspaceRoot = original.reference.workspaceRoot,
                host = IdeReadHostLifetime.fromBoundary(owner),
                epoch = epoch,
                contentView = view,
                version = encoded.version,
            )
        return (LiveChangeBasis.observe(reference, original.model) as? Refinement.Refined)?.value
    }
}

@Serializable private data class BodyReceiptDocument(val identity: String, val content: BodyReceiptContent)

@Serializable
private data class BodyReceiptContent(
    override val version: Int,
    override val kind: String,
    override val plan: String,
    override val after: BodyReceiptAfter,
    override val postimage: String,
    override val freshReference: String,
    override val diagnosticScope: String,
    val approval: LiveReceiptApproval,
    override val recovery: LiveReceiptRecovery,
) : BodyReceiptFacts

@Serializable
private data class BodyReceiptAfter(
    val owner: String,
    val epoch: Long,
    val contentView: String,
    val version: Int,
)

private interface BodyReceiptFacts {
    val version: Int
    val kind: String
    val plan: String
    val after: BodyReceiptAfter
    val postimage: String
    val freshReference: String
    val diagnosticScope: String
    val recovery: LiveReceiptRecovery
}

@Serializable private data class BodyReceiptDocumentV2(val identity: String, val content: BodyReceiptContentV2)

@Serializable
private data class BodyReceiptContentV2(
    override val version: Int,
    override val kind: String,
    override val plan: String,
    override val after: BodyReceiptAfter,
    override val postimage: String,
    override val freshReference: String,
    override val diagnosticScope: String,
    val execution: LocalEndpointExecutionDocument,
    override val recovery: LiveReceiptRecovery,
) : BodyReceiptFacts
