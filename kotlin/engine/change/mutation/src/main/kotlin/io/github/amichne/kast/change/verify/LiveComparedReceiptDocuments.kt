package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import io.github.amichne.kast.symbol.contract.storedText
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal const val LIVE_ADD_DECLARATION_RECEIPT_KIND = "LIVE_ADD_DECLARATION_RECEIPT"

/** Strict in both directions: a receipt document has each known field and no other. */
internal val liveReceiptJson = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = false
}

/** Codec version 3: the document of a receipt that records the scope of its binding comparison. */
@OptIn(ReceiptCodec::class)
internal fun decodeComparedReceipt(
    paths: MutationPathSyntax,
    encoded: String,
): Refinement<HistoricalLiveAddDeclarationReceipt, LiveReceiptFailure> {
    val document =
        try {
            liveReceiptJson.decodeFromString<LiveReceiptDocumentV3>(encoded)
        } catch (_: SerializationException) {
            return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
        } catch (_: IllegalArgumentException) {
            return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
        }
    if (
        document.content.version != LiveAddDeclarationReceiptCodec.VERSION ||
            document.content.kind != LIVE_ADD_DECLARATION_RECEIPT_KIND
    )
        return Refinement.Rejected(LiveReceiptFailure.VERSION_UNSUPPORTED)
    val body = document.content.body
    val plan =
        when (val decoded = LiveAddDeclarationPlanCodec.decode(body.plan.toString())) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected -> return Refinement.Rejected(LiveReceiptFailure.PLAN_MISMATCH)
        }
    val execution =
        when (val decoded = decodeReceiptExecution(paths, body.execution, plan)) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected -> return decoded
        }
    val scope =
        BindingComparisonScope.entries.singleOrNull { it.name == body.bindingComparison.scope }
            ?: return Refinement.Rejected(LiveReceiptFailure.MALFORMED)
    val bindings =
        when (
            val decoded =
                HistoricalBindingComparison.Compared.restore(
                    scope,
                    body.bindingComparison.introducedDeclarations,
                    body.bindingComparison.referencesInsideAddedText,
                )
        ) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected -> return decoded
        }
    val restored =
        when (val decoded = decodeReceiptBody(body, execution, bindings)) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected -> return decoded
        }
    if (restored.identity.spelling() != document.identity)
        return Refinement.Rejected(LiveReceiptFailure.IDENTITY_MISMATCH)
    return if (LiveAddDeclarationReceiptCodec.encode(restored) == encoded) Refinement.Refined(restored)
    else Refinement.Rejected(LiveReceiptFailure.MALFORMED)
}

internal fun comparedReceiptContent(
    receipt: HistoricalLiveAddDeclarationReceipt,
    execution: HistoricalLiveExecution.LocalEndpointOperation,
    bindings: HistoricalBindingComparison.Compared,
): LiveReceiptContentV3 {
    val plan = liveReceiptJson.parseToJsonElement(LiveAddDeclarationPlanCodec.encode(receipt.plan)).jsonObject
    return LiveReceiptContentV3(
        LiveAddDeclarationReceiptCodec.VERSION,
        LIVE_ADD_DECLARATION_RECEIPT_KIND,
        LiveReceiptBodyV3(
            plan = plan,
            after = receiptAfterDocument(receipt, plan),
            source = receipt.source.path.value,
            postimage = receipt.postimage.value,
            anchor = receiptAnchorDocument(receipt.anchor),
            delta =
                LiveReceiptDelta(
                    receipt.observedDelta.packageName,
                    receipt.observedDelta.declarationName,
                    receipt.observedDelta.declarationKind.name,
                ),
            evidence = receipt.evidence,
            execution = execution.document(),
            recovery =
                LiveReceiptRecovery(
                    receipt.recovery.binding.value,
                    receipt.recovery.preparedDigest.spelling(),
                    receipt.recovery.appliedDigest.spelling(),
                ),
            semanticObligations = receipt.semanticObligations.map { it.name },
            liveObligations = receipt.liveObligations.map { it.name },
            bindingComparison =
                LiveReceiptBindingComparison(
                    scope = bindings.scope.name,
                    introducedDeclarations = bindings.introducedDeclarations,
                    referencesInsideAddedText = bindings.referencesInsideAddedText,
                ),
        ),
    )
}

internal fun receiptAfterDocument(receipt: HistoricalLiveAddDeclarationReceipt, plan: JsonObject): LiveReceiptAfter {
    val reference = receipt.after.reference
    return LiveReceiptAfter(
        root = reference.workspaceRoot.value,
        owner = reference.host.value.toString(),
        epoch = reference.epoch.value,
        contentView = reference.contentView.name,
        version = reference.version,
        model = plan.getValue("model"),
    )
}

internal fun receiptAnchorDocument(anchor: CompilerGroundedSymbolEvidence): LiveReceiptAnchor {
    val qualified =
        when (val identity = anchor.qualifiedIdentity) {
            is ExactDeclarationQualifiedIdentity.Available -> identity.value
            ExactDeclarationQualifiedIdentity.Unavailable -> null
        }
    return LiveReceiptAnchor(
        start = anchor.range.startInclusive,
        end = anchor.range.endExclusive,
        name = anchor.name.value,
        qualifiedIdentity = qualified,
        kind = anchor.kind.name,
        signature = anchor.signature.canonicalEncoding().value,
        compilerIdentity = anchor.compilerIdentity.value,
        overload = anchor.overload.storedText(),
    )
}
