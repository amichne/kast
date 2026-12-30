package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings

/** The exact generated request preparations consumed by the coordinator. */
class CanonicalCliRequestPreparers(
    val sourceRead: OperationRequestPreparer<SourceReadRequest>,
    val queryRun: OperationRequestPreparer<QueryRunRequest>,
    val diagnosticCheck: OperationRequestPreparer<DiagnosticCheckRequest>,
    val declaredEffectsCheck:
        OperationRequestPreparer<io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRequest>,
    val callReplacementPlan: OperationRequestPreparer<CallReplacementPlanRequest>,
    val inspectionRun: OperationRequestPreparer<InspectionRunRequest>,
    val changePlan: OperationRequestPreparer<ChangePlanRequest>,
    val changeApply: OperationRequestPreparer<ChangeApplyRequest>,
    val changeRecover: OperationRequestPreparer<ChangeRecoverRequest>,
    val changeRestore: OperationRequestPreparer<ChangeRestoreRequest>,
    val changeCleanup: OperationRequestPreparer<ChangeCleanupRequest>,
)

/** Captures every generated wire binding behind its concrete request type. */
fun canonicalCliRequestPreparers(): CanonicalCliRequestPreparers =
    CanonicalCliRequestPreparers(
        sourceRead = TypedOperationProjection(CanonicalOperationWireBindings.sourceRead, sourceReadCliProjector),
        queryRun = TypedOperationProjection(CanonicalOperationWireBindings.queryRun, queryRunCliProjector),
        diagnosticCheck =
            TypedOperationProjection(CanonicalOperationWireBindings.diagnosticCheck, diagnosticCheckCliProjector),
        declaredEffectsCheck =
            TypedOperationProjection(
                CanonicalOperationWireBindings.declaredEffectsCheck,
                declaredEffectsCheckCliProjector,
            ),
        callReplacementPlan =
            TypedOperationProjection(
                CanonicalOperationWireBindings.callReplacementPlan,
                callReplacementPlanCliProjector,
            ),
        inspectionRun =
            TypedOperationProjection(CanonicalOperationWireBindings.inspectionRun, inspectionRunCliProjector),
        changePlan = TypedOperationProjection(CanonicalOperationWireBindings.changePlan, changePlanCliProjector),
        changeApply = TypedOperationProjection(CanonicalOperationWireBindings.changeApply, changeApplyCliProjector),
        changeRecover =
            TypedOperationProjection(CanonicalOperationWireBindings.changeRecover, changeRecoverCliProjector),
        changeRestore =
            TypedOperationProjection(CanonicalOperationWireBindings.changeRestore, changeRestoreCliProjector),
        changeCleanup =
            TypedOperationProjection(CanonicalOperationWireBindings.changeCleanup, changeCleanupCliProjector),
    )
