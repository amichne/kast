@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli

import io.github.amichne.kast.protocol.contract.ImpactCallFrameDocument
import io.github.amichne.kast.protocol.contract.ImpactCallTargetDocument
import io.github.amichne.kast.protocol.contract.ImpactCallbackInputFailureDocument
import io.github.amichne.kast.protocol.contract.ImpactCaptureInvocationDocument
import io.github.amichne.kast.protocol.contract.ImpactCapturedBodyDocument
import io.github.amichne.kast.protocol.contract.ImpactCompilerTransferDocument
import io.github.amichne.kast.protocol.contract.ImpactDeclarationReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactDeclaredCallbackTargetDocument
import io.github.amichne.kast.protocol.contract.ImpactDeclaredCallbackValueBindingDocument
import io.github.amichne.kast.protocol.contract.ImpactExecutionOwnerDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowDomainDocument
import io.github.amichne.kast.protocol.contract.ImpactImplementationDispatchDocument
import io.github.amichne.kast.protocol.contract.ImpactInvocationReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceRangeDocument
import io.github.amichne.kast.protocol.contract.ImpactValueConditionOriginDocument
import io.github.amichne.kast.protocol.contract.ImpactValueRoleDocument
import io.github.amichne.kast.protocol.contract.ImpactValueSiteReferenceDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalCallbackSchemaDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.LocalDeclarationAddressCliDocument
import io.github.amichne.kast.protocol.wire.presentation.SourceRangeCliDocument
import java.util.IdentityHashMap
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nonNullOriginal

/** Only the registry's actual serializer descriptors establish a reusable definition address. */
internal class CanonicalSchemaReferences
private constructor(private val names: IdentityHashMap<SerialDescriptor, String>) {
    fun name(descriptor: SerialDescriptor): String? = names[descriptor.nonNullOriginal]

    companion object {
        val None = from(emptyMap())

        /** The shapes whose definition is the generated schema alone. A sub-query holds steps that hold sub-queries. */
        val sharedSerializers: Map<String, KSerializer<*>> by lazy {
            CanonicalCallbackSchemaDocuments.serializers +
                CanonicalReviewedSchemaDocuments.serializers +
                CanonicalNativeFailureSchemaDocuments.serializers +
                mapOf("querySubquery" to QuerySubqueryDocument.serializer())
        }
        val Installed by lazy {
            from(
                sharedSerializers +
                    mapOf(
                        "callbackObservation" to CanonicalQueryCliDocuments.callbackObservationSerializer,
                        "callableObservation" to CanonicalQueryCliDocuments.callableObservationSerializer,
                        "queryResultItem" to CanonicalQueryCliDocuments.itemSerializer,
                        "localDeclarationAddress" to LocalDeclarationAddressCliDocument.serializer(),
                        "sourceRangeCli" to SourceRangeCliDocument.serializer(),
                        "impactSemanticBasis" to ImpactSemanticBasisDocument.serializer(),
                        "impactSourceRange" to ImpactSourceRangeDocument.serializer(),
                        "impactDeclarationReference" to ImpactDeclarationReferenceDocument.serializer(),
                        "impactDeclaredCallbackTarget" to ImpactDeclaredCallbackTargetDocument.serializer(),
                        "impactDeclaredCallbackValueBinding" to ImpactDeclaredCallbackValueBindingDocument.serializer(),
                        "impactInvocationReference" to ImpactInvocationReferenceDocument.serializer(),
                        "impactExecutionOwner" to ImpactExecutionOwnerDocument.serializer(),
                        "impactCapturedBody" to ImpactCapturedBodyDocument.serializer(),
                        "impactCaptureInvocation" to ImpactCaptureInvocationDocument.serializer(),
                        "impactCallFrame" to ImpactCallFrameDocument.serializer(),
                        "impactCallTarget" to ImpactCallTargetDocument.serializer(),
                        "impactValueConditionOrigin" to ImpactValueConditionOriginDocument.serializer(),
                        "impactValueRole" to ImpactValueRoleDocument.serializer(),
                        "impactValueSiteReference" to ImpactValueSiteReferenceDocument.serializer(),
                        "impactCompilerTransfer" to ImpactCompilerTransferDocument.serializer(),
                        "impactImplementationDispatch" to ImpactImplementationDispatchDocument.serializer(),
                        "impactCallbackInputFailure" to ImpactCallbackInputFailureDocument.serializer(),
                        "impactFlowDomain" to ImpactFlowDomainDocument.serializer(),
                    )
            )
        }

        fun from(serializers: Map<String, KSerializer<*>>): CanonicalSchemaReferences {
            val names = IdentityHashMap<SerialDescriptor, String>()
            serializers.forEach { (name, serializer) ->
                check(names.put(serializer.descriptor, name) == null) { "Conflicting canonical schema address: $name" }
            }
            return CanonicalSchemaReferences(names)
        }
    }
}
