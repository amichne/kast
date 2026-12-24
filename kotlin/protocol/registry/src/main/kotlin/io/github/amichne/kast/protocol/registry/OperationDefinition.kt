package io.github.amichne.kast.protocol.registry

import io.github.amichne.kast.kernel.CapabilityId
import io.github.amichne.kast.kernel.CapabilityMarker
import io.github.amichne.kast.kernel.OperationId
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.OperationQualification
import io.github.amichne.kast.protocol.contract.OperationRejection
import io.github.amichne.kast.protocol.contract.OperationRequest
import io.github.amichne.kast.protocol.contract.OperationResult
import io.github.amichne.kast.protocol.contract.OperationTypeBinding
import io.github.amichne.kast.protocol.contract.SchemaIdentity
import kotlin.reflect.KClass

/**
 * Complete host-neutral metadata for one permanent public operation.
 *
 * This type deliberately contains no handler, function, runtime capability, or implementation reference. Later
 * composition may bind executable authority to [id] without weakening this contract.
 */
data class OperationDefinition<
    Request : OperationRequest,
    Result : OperationResult,
    Capability : CapabilityMarker,
    Qualification : OperationQualification,
    Rejection : OperationRejection,
>(
    val operation: CanonicalOperation,
    val types: OperationTypeBinding<Request, Result, Qualification, Rejection>,
    val requiredCapability: CapabilityId,
    val capabilityType: KClass<Capability>,
    val lane: OperationLane,
    val effect: OperationEffect,
    val cost: OperationCost,
    val scope: OperationScope,
    val budget: ResourceBudget,
    val completeness: CompletenessPolicy,
    val hostedExposure: HostedExposure,
    val hostedVariants: HostedVariants = HostedVariants.None,
) : OperationMetadata {
    val executionBudget: OperationExecutionBudget
        get() = OperationExecutionBudget.forOperation(operation)

    override val id: OperationId
        get() = operation.id

    val requestType: KClass<Request>
        get() = types.requestType

    val resultType: KClass<Result>
        get() = types.resultType

    val qualificationType: KClass<Qualification>
        get() = types.qualificationType

    val rejectionType: KClass<Rejection>
        get() = types.rejectionType

    val schema: SchemaIdentity
        get() = types.schema
}
