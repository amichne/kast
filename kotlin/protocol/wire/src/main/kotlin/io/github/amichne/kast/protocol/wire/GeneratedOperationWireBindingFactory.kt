package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.OperationQualification
import io.github.amichne.kast.protocol.contract.OperationRejection
import io.github.amichne.kast.protocol.contract.OperationRequest
import io.github.amichne.kast.protocol.contract.OperationResult
import io.github.amichne.kast.protocol.registry.OperationDefinition
import kotlinx.serialization.KSerializer

/** Public construction boundary for bindings backed only by compiler-generated serializers. */
object GeneratedOperationWireBindingFactory {
    private val codecFactory = GeneratedWireCodecFactory(wireJson)

    /**
     * Proof transition: `OperationDefinition + four generated KSerializer values -> OperationWireBinding`.
     *
     * Establishes one binding whose request, result, qualification, and rejection documents all cross the shared wire
     * JSON boundary through the supplied compiler-generated factories. Raw JSON elements remain private to the
     * resulting codecs.
     */
    fun <
        Request : OperationRequest,
        Result : OperationResult,
        Qualification : OperationQualification,
        Rejection : OperationRejection,
    > create(
        definition: OperationDefinition<Request, Result, *, Qualification, Rejection>,
        request: KSerializer<Request>,
        result: KSerializer<Result>,
        qualification: KSerializer<Qualification>,
        rejection: KSerializer<Rejection>,
    ): OperationWireBinding<Request, Result, Qualification, Rejection> =
        OperationWireBinding(
            definition,
            GeneratedOperationSerializers(
                request = codecFactory.create(request),
                result = codecFactory.create(result),
                qualification = codecFactory.create(qualification),
                rejection = codecFactory.create(rejection),
            ),
        )
}
