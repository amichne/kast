package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreQualification
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.validateImpactCompletion
import io.github.amichne.kast.protocol.registry.CanonicalOperationDefinitions
import io.github.amichne.kast.protocol.registry.OperationRegistryArtifact
import kotlinx.serialization.Serializable

@Serializable
private data class OperationRegistryDocument(
    val schemaVersion: Int,
    val operations: List<OperationRegistryOperationDocument>,
)

@Serializable
private data class OperationRegistryOperationDocument(
    val operationId: String,
    val hostedExposure: String,
    val intents: List<String>,
)

/** Sole generated serializer binding catalog for the production operation definitions. */
object CanonicalOperationWireBindings {
    val operationRegistryDocument: String =
        wireJson.encodeToString(
            OperationRegistryDocument.serializer(),
            OperationRegistryDocument(
                schemaVersion = 2,
                operations =
                    OperationRegistryArtifact.from(CanonicalOperationDefinitions.registry).entries.map { entry ->
                        OperationRegistryOperationDocument(
                            operationId = entry.operationId.value,
                            hostedExposure = entry.hostedExposure.name.lowercase(),
                            intents = entry.hostedIntentIds,
                        )
                    },
            ),
        ) + "\n"

    /** Prints the generated registry document for the Gradle-owned resource boundary. */
    @JvmStatic
    fun main(arguments: Array<String>) {
        require(arguments.isEmpty()) { "operation registry projection accepts no arguments" }
        print(operationRegistryDocument)
    }

    val workspaceLifecycle =
        OperationWireBinding(
            CanonicalOperationDefinitions.workspaceLifecycle,
            GeneratedOperationSerializers(
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.WorkspaceLifecycleRequest.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.IdeLifecycleResult.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.IdeLifecycleQualification.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.IdeLifecycleFailure.serializer()),
            ),
        )
    val sourceRead =
        OperationWireBinding(
            CanonicalOperationDefinitions.sourceRead,
            GeneratedOperationSerializers(
                CanonicalSourceReadSerializers.request,
                CanonicalSourceReadSerializers.result,
                CanonicalSourceReadSerializers.qualification,
                CanonicalSourceReadSerializers.rejection,
                ReadRejectionBudgets.source,
            ),
        )
    val queryRun =
        OperationWireBinding(
            CanonicalOperationDefinitions.queryRun,
            GeneratedOperationSerializers(
                CanonicalQuerySerializers.request,
                CanonicalQuerySerializers.result,
                CanonicalQuerySerializers.qualification,
                CanonicalQuerySerializers.rejection,
                ReadRejectionBudgets.query,
                validateComplete = { result ->
                    when (val admission = result.validateImpactCompletion()) {
                        is Refinement.Refined -> Refinement.Refined(Unit)
                        is Refinement.Rejected ->
                            Refinement.Rejected(WireFailure.InvalidImpactAccounting(admission.failure))
                    }
                },
            ),
        )
    val diagnosticCheck =
        OperationWireBinding(
            CanonicalOperationDefinitions.diagnosticCheck,
            GeneratedOperationSerializers(
                CanonicalReadSerializers.diagnosticCheckRequest,
                CanonicalReadSerializers.diagnosticCheckResult,
                CanonicalReadSerializers.diagnosticCheckQualification,
                CanonicalReadSerializers.diagnosticCheckRejection,
                ReadRejectionBudgets.diagnostic,
            ),
        )
    val declaredEffectsCheck =
        OperationWireBinding(
            CanonicalOperationDefinitions.declaredEffectsCheck,
            GeneratedOperationSerializers(
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRequest.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection.serializer()),
            ),
        )
    val callReplacementPlan =
        OperationWireBinding(
            CanonicalOperationDefinitions.callReplacementPlan,
            GeneratedOperationSerializers(
                request =
                    GeneratedWireCodecFactory(wireJson)
                        .create(io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest.serializer()),
                result =
                    GeneratedWireCodecFactory(wireJson)
                        .create(io.github.amichne.kast.protocol.contract.CallReplacementPlanResult.serializer()),
                qualification =
                    GeneratedWireCodecFactory(wireJson)
                        .create(io.github.amichne.kast.protocol.contract.CallReplacementPlanQualification.serializer()),
                rejection =
                    GeneratedWireCodecFactory(wireJson)
                        .create(io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection.serializer()),
            ),
        )
    val changePlan =
        OperationWireBinding(
            CanonicalOperationDefinitions.changePlan,
            GeneratedOperationSerializers(
                CanonicalChangeSerializers.changePlanRequest,
                CanonicalChangeSerializers.changePlanResult,
                CanonicalChangeSerializers.changePlanQualification,
                CanonicalChangeSerializers.changePlanRejection,
            ),
        )
    val change =
        OperationWireBinding(
            CanonicalOperationDefinitions.change,
            GeneratedOperationSerializers(
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.ChangeRequest.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.ChangeResult.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.ChangeQualification.serializer()),
                GeneratedWireCodecFactory(wireJson)
                    .create(io.github.amichne.kast.protocol.contract.ChangeRejection.serializer()),
            ),
        )
    val changeApply =
        OperationWireBinding(
            CanonicalOperationDefinitions.changeApply,
            GeneratedOperationSerializers(
                CanonicalChangeSerializers.changeApplyRequest,
                CanonicalChangeSerializers.changeApplyResult,
                CanonicalChangeSerializers.changeApplyQualification,
                CanonicalChangeSerializers.changeApplyRejection,
            ),
        )
    val changeRecover =
        OperationWireBinding(
            CanonicalOperationDefinitions.changeRecover,
            GeneratedOperationSerializers(
                CanonicalChangeSerializers.changeRecoverRequest,
                CanonicalChangeSerializers.changeRecoverResult,
                CanonicalChangeSerializers.changeRecoverQualification,
                CanonicalChangeSerializers.changeRecoverRejection,
            ),
        )

    val changeRestore =
        OperationWireBinding(
            CanonicalOperationDefinitions.changeRestore,
            GeneratedOperationSerializers(
                request = GeneratedWireCodecFactory(wireJson).create(ChangeRestoreRequest.serializer()),
                result = GeneratedWireCodecFactory(wireJson).create(ChangeRestoreResult.serializer()),
                qualification = GeneratedWireCodecFactory(wireJson).create(ChangeRestoreQualification.serializer()),
                rejection = GeneratedWireCodecFactory(wireJson).create(ChangeRestoreRejection.serializer()),
            ),
        )

    internal val table: OperationWireTable =
        when (
            val construction =
                OperationWireTable.create(
                    listOf(
                        workspaceLifecycle,
                        queryRun,
                        sourceRead,
                        diagnosticCheck,
                        declaredEffectsCheck,
                        callReplacementPlan,
                        change,
                        changePlan,
                        changeApply,
                        changeRecover,
                        changeRestore,
                    )
                )
        ) {
            is OperationWireTableConstruction.Created -> construction.table
            is OperationWireTableConstruction.Rejected ->
                error("Invalid generated canonical operation serializer table: ${construction.failures}")
        }
}
