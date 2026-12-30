package io.github.amichne.kast.protocol.registry

import io.github.amichne.kast.protocol.contract.CallReplacementPlanCapability
import io.github.amichne.kast.protocol.contract.CallReplacementPlanQualification
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyCapability
import io.github.amichne.kast.protocol.contract.ChangeApplyQualification
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeCapability
import io.github.amichne.kast.protocol.contract.ChangeCleanupCapability
import io.github.amichne.kast.protocol.contract.ChangeCleanupQualification
import io.github.amichne.kast.protocol.contract.ChangeCleanupRejection
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.ChangeCleanupResult
import io.github.amichne.kast.protocol.contract.ChangePlanCapability
import io.github.amichne.kast.protocol.contract.ChangePlanQualification
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangePlanResult
import io.github.amichne.kast.protocol.contract.ChangeQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverCapability
import io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverRejection
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRejection
import io.github.amichne.kast.protocol.contract.ChangeRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreCapability
import io.github.amichne.kast.protocol.contract.ChangeRestoreQualification
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.ChangeResult
import io.github.amichne.kast.protocol.contract.DiagnosticCheckCapability
import io.github.amichne.kast.protocol.contract.DiagnosticCheckFailure
import io.github.amichne.kast.protocol.contract.DiagnosticCheckQualification
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.InspectionRunCapability
import io.github.amichne.kast.protocol.contract.InspectionRunQualification
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import io.github.amichne.kast.protocol.contract.QueryRunCapability
import io.github.amichne.kast.protocol.contract.QueryRunFailure
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.SourceReadCapability
import io.github.amichne.kast.protocol.contract.SourceReadFailure
import io.github.amichne.kast.protocol.contract.SourceReadQualification
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.SourceReadResult

/** Sole metadata catalog for canonical operations and their explicit publication authority. */
object CanonicalOperationDefinitions {
    val workspaceLifecycle =
        definition(
            CanonicalOperation.WORKSPACE_LIFECYCLE,
            io.github.amichne.kast.protocol.contract.WorkspaceLifecycleRequest::class,
            io.github.amichne.kast.protocol.contract.IdeLifecycleResult::class,
            io.github.amichne.kast.protocol.contract.IdeLifecycleQualification::class,
            io.github.amichne.kast.protocol.contract.IdeLifecycleFailure::class,
            io.github.amichne.kast.protocol.contract.IdeLifecycleCapability::class,
            OperationLane.REGISTERED_LONG_WORK,
            OperationEffect.INTELLIJ_READ_AND_PERSISTENCE_WRITE,
            OperationCost.PHYSICAL_EFFECT,
            OperationScope.WORKSPACE,
            CompletenessPolicy.QUALIFIED_ALLOWED,
            HostedExposure.PUBLIC,
        )

    val sourceRead =
        definition(
            CanonicalOperation.SOURCE_READ,
            SourceReadRequest::class,
            SourceReadResult::class,
            SourceReadQualification::class,
            SourceReadFailure::class,
            SourceReadCapability::class,
            OperationLane.SCOPED_SEMANTIC_READ,
            OperationEffect.INTELLIJ_READ,
            OperationCost.BOUNDED_READ,
            OperationScope.SOURCE,
            CompletenessPolicy.QUALIFIED_ALLOWED,
            HostedExposure.PUBLIC,
            schema = schema("kast.source.read.v7"),
        )

    val queryRun =
        definition(
            CanonicalOperation.QUERY_RUN,
            QueryRunRequest::class,
            QueryRunResult::class,
            QueryRunQualification::class,
            QueryRunFailure::class,
            QueryRunCapability::class,
            OperationLane.SCOPED_SEMANTIC_READ,
            OperationEffect.INTELLIJ_READ,
            OperationCost.BOUNDED_READ,
            OperationScope.WORKSPACE,
            CompletenessPolicy.QUALIFIED_ALLOWED,
            HostedExposure.PUBLIC,
            schema = schema("kast.query.run.v11"),
        )

    val diagnosticCheck =
        definition(
            CanonicalOperation.DIAGNOSTIC_CHECK,
            DiagnosticCheckRequest::class,
            DiagnosticCheckResult::class,
            DiagnosticCheckQualification::class,
            DiagnosticCheckFailure::class,
            DiagnosticCheckCapability::class,
            OperationLane.SCOPED_SEMANTIC_READ,
            OperationEffect.INTELLIJ_READ,
            OperationCost.BOUNDED_READ,
            OperationScope.PROJECT,
            CompletenessPolicy.QUALIFIED_ALLOWED,
            HostedExposure.PUBLIC,
            schema = schema("kast.diagnostic.check.v6"),
        )

    val declaredEffectsCheck =
        definition(
            CanonicalOperation.DECLARED_EFFECTS_CHECK,
            io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRequest::class,
            io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult::class,
            io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification::class,
            io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection::class,
            io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckCapability::class,
            OperationLane.SCOPED_SEMANTIC_READ,
            OperationEffect.INTELLIJ_READ,
            OperationCost.BOUNDED_READ,
            OperationScope.WORKSPACE,
            CompletenessPolicy.QUALIFIED_ALLOWED,
            HostedExposure.PUBLIC,
            schema = schema("kast.declared-effects.check.v3"),
        )

    /** The dry run reads the compiler and writes nothing, so a change of the workspace is never its effect. */
    val callReplacementPlan =
        definition(
            operation = CanonicalOperation.CALL_REPLACEMENT_PLAN,
            requestType = CallReplacementPlanRequest::class,
            resultType = CallReplacementPlanResult::class,
            qualificationType = CallReplacementPlanQualification::class,
            rejectionType = CallReplacementPlanRejection::class,
            capabilityType = CallReplacementPlanCapability::class,
            lane = OperationLane.SCOPED_SEMANTIC_READ,
            effect = OperationEffect.INTELLIJ_READ,
            cost = OperationCost.BOUNDED_READ,
            scope = OperationScope.WORKSPACE,
            completeness = CompletenessPolicy.COMPLETE_REQUIRED,
            hostedExposure = HostedExposure.PUBLIC,
            schema = schema("kast.call-replacement.plan.v1"),
        )

    val inspectionRun =
        definition(
            operation = CanonicalOperation.INSPECTION_RUN,
            requestType = InspectionRunRequest::class,
            resultType = InspectionRunResult::class,
            qualificationType = InspectionRunQualification::class,
            rejectionType = InspectionRunRejection::class,
            capabilityType = InspectionRunCapability::class,
            lane = OperationLane.SCOPED_SEMANTIC_READ,
            effect = OperationEffect.INTELLIJ_READ,
            cost = OperationCost.BOUNDED_READ,
            scope = OperationScope.WORKSPACE,
            completeness = CompletenessPolicy.QUALIFIED_ALLOWED,
            hostedExposure = HostedExposure.PUBLIC,
            schema = schema("kast.inspection.run.v1"),
        )

    val change =
        definition(
            CanonicalOperation.CHANGE,
            ChangeRequest::class,
            ChangeResult::class,
            ChangeQualification::class,
            ChangeRejection::class,
            ChangeCapability::class,
            OperationLane.SOURCE_WRITE,
            OperationEffect.INTELLIJ_WRITE,
            OperationCost.PHYSICAL_EFFECT,
            OperationScope.FILE,
            CompletenessPolicy.COMPLETE_REQUIRED,
            HostedExposure.PUBLIC,
            hostedVariants = HostedVariants.Intents(setOf(HostedChangeIntent.ADD_DECLARATION)),
            schema = schema("kast.change.run.v5"),
        )

    val changePlan =
        definition(
            CanonicalOperation.CHANGE_PLAN,
            ChangePlanRequest::class,
            ChangePlanResult::class,
            ChangePlanQualification::class,
            ChangePlanRejection::class,
            ChangePlanCapability::class,
            OperationLane.DERIVED_WRITE,
            OperationEffect.NONE,
            OperationCost.BOUNDED_READ,
            OperationScope.SYMBOL,
            CompletenessPolicy.COMPLETE_REQUIRED,
            HostedExposure.PUBLIC,
            hostedVariants = HostedVariants.Intents(setOf(HostedChangeIntent.ADD_DECLARATION)),
            schema = schema("kast.change.plan.v4"),
        )

    val changeApply =
        definition(
            operation = CanonicalOperation.CHANGE_APPLY,
            requestType = ChangeApplyRequest::class,
            resultType = ChangeApplyResult::class,
            qualificationType = ChangeApplyQualification::class,
            rejectionType = ChangeApplyRejection::class,
            capabilityType = ChangeApplyCapability::class,
            lane = OperationLane.SOURCE_WRITE,
            effect = OperationEffect.INTELLIJ_WRITE,
            cost = OperationCost.PHYSICAL_EFFECT,
            scope = OperationScope.FILE,
            completeness = CompletenessPolicy.COMPLETE_REQUIRED,
            hostedExposure = HostedExposure.PUBLIC,
            schema = schema("kast.change.apply.v6"),
        )

    val changeRecover =
        definition(
            CanonicalOperation.CHANGE_RECOVER,
            ChangeRecoverRequest::class,
            ChangeRecoverResult::class,
            ChangeRecoverQualification::class,
            ChangeRecoverRejection::class,
            ChangeRecoverCapability::class,
            OperationLane.SOURCE_WRITE,
            OperationEffect.INTELLIJ_WRITE,
            OperationCost.PHYSICAL_EFFECT,
            OperationScope.FILE,
            CompletenessPolicy.COMPLETE_REQUIRED,
            HostedExposure.PUBLIC,
            schema = schema("kast.change.recover.v3"),
        )

    /** The user asks for this effect. `change.recover` is the automatic rollback of a run that failed. */
    val changeRestore =
        definition(
            operation = CanonicalOperation.CHANGE_RESTORE,
            requestType = ChangeRestoreRequest::class,
            resultType = ChangeRestoreResult::class,
            qualificationType = ChangeRestoreQualification::class,
            rejectionType = ChangeRestoreRejection::class,
            capabilityType = ChangeRestoreCapability::class,
            lane = OperationLane.SOURCE_WRITE,
            effect = OperationEffect.INTELLIJ_WRITE,
            cost = OperationCost.PHYSICAL_EFFECT,
            scope = OperationScope.FILE,
            completeness = CompletenessPolicy.COMPLETE_REQUIRED,
            hostedExposure = HostedExposure.PUBLIC,
            schema = schema("kast.change.restore.v1"),
        )

    val changeCleanup =
        definition(
            operation = CanonicalOperation.CHANGE_CLEANUP,
            requestType = ChangeCleanupRequest::class,
            resultType = ChangeCleanupResult::class,
            qualificationType = ChangeCleanupQualification::class,
            rejectionType = ChangeCleanupRejection::class,
            capabilityType = ChangeCleanupCapability::class,
            lane = OperationLane.SOURCE_WRITE,
            effect = OperationEffect.INTELLIJ_WRITE,
            cost = OperationCost.PHYSICAL_EFFECT,
            scope = OperationScope.WORKSPACE,
            completeness = CompletenessPolicy.QUALIFIED_ALLOWED,
            hostedExposure = HostedExposure.PUBLIC,
            schema = schema("kast.change.cleanup.v1"),
        )

    val all: List<OperationDefinition<*, *, *, *, *>> =
        listOf(
            workspaceLifecycle,
            queryRun,
            sourceRead,
            diagnosticCheck,
            declaredEffectsCheck,
            callReplacementPlan,
            inspectionRun,
            change,
            changePlan,
            changeApply,
            changeRecover,
            changeRestore,
            changeCleanup,
        )

    /** The one immutable production registry proven exact over [all]. */
    val registry: OperationRegistry =
        when (val construction = OperationRegistry.create(all)) {
            is OperationRegistryConstruction.Created -> construction.registry
            is OperationRegistryConstruction.Rejected ->
                error("Invalid canonical operation registry: ${construction.failures}")
        }
}
