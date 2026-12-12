package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class IdeHostCompatibilityPolicyTest {
    private val baseline =
        IdeHostCompatibilityCandidate(
            ideBuild = "263.8311.190",
            kotlinPluginBuild = "263.8311.190-IJ",
            kastPluginVersion = "1.2.3",
            runtimeProtocolIdentity = "kast.ide-hosted.runtime.v1",
            operationRegistryDigest = "sha256:" + "1".repeat(64),
            wireSchemaDigest = "sha256:" + "2".repeat(64),
            capabilities = emptyList(),
        )
    private val policy =
        when (val result = IdeHostCompatibilityPolicy.define(baseline)) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> fail("baseline rejected: ${result.failure}")
        }

    @Test
    fun `reviewed platform builds are admitted with their observed identities retained`() {
        for (build in listOf("263.1.1", "263.7307.200", "263.8311.190", "263.20000.200")) {
            val candidate =
                baseline.copy(ideBuild = build, kotlinPluginBuild = "${build.substringBefore('.')}.20001.201-IJ")
            val admitted =
                when (val result = policy.admit(candidate)) {
                    is IdeHostCompatibilityAdmission.Admitted -> result.compatibility
                    is IdeHostCompatibilityAdmission.Rejected -> fail("$build rejected: ${result.failure}")
                }
            assertEquals(candidate.ideBuild, admitted.ideBuild.value)
            assertEquals(candidate.kotlinPluginBuild, admitted.kotlinPluginBuild.value)
            assertEquals(baseline.wireSchemaDigest, admitted.wireSchemaDigest.value)
        }
    }

    @Test
    fun `IDEA and Kotlin builds outside reviewed platforms retain typed mismatches`() {
        for (line in listOf("261", "262", "264")) {
            assertMismatch(baseline.copy(ideBuild = "$line.10315.125"), IdeHostCompatibilityField.IDE_BUILD)
            assertMismatch(
                baseline.copy(kotlinPluginBuild = "$line.10315.125-IJ"),
                IdeHostCompatibilityField.KOTLIN_PLUGIN_BUILD,
            )
        }
    }

    @Test
    fun `reviewed IDEA and Kotlin lines must match each other`() {
        assertMismatch(
            baseline.copy(kotlinPluginBuild = "262.10315.125-IJ"),
            IdeHostCompatibilityField.KOTLIN_PLUGIN_BUILD,
        )
    }

    @Test
    fun `release line compatibility retains implementation provenance and checks the exact contract`() {
        val candidate = baseline.copy(ideBuild = "263.20000.200", kotlinPluginBuild = "263.20000.200-IJ")
        val mixed =
            assertInstanceOf(
                IdeHostCompatibilityAdmission.Admitted::class.java,
                policy.admit(candidate.copy(kastPluginVersion = "1.2.4")),
            )
        assertEquals("1.2.4", mixed.compatibility.kastPluginVersion.value)
        assertMismatch(
            candidate.copy(runtimeProtocolIdentity = "kast.ide-hosted.runtime.v2"),
            IdeHostCompatibilityField.RUNTIME_PROTOCOL_IDENTITY,
        )
        assertMismatch(
            candidate.copy(operationRegistryDigest = "sha256:" + "3".repeat(64)),
            IdeHostCompatibilityField.OPERATION_REGISTRY_DIGEST,
        )
        assertMismatch(
            candidate.copy(wireSchemaDigest = "sha256:" + "3".repeat(64)),
            IdeHostCompatibilityField.WIRE_SCHEMA_DIGEST,
        )
        assertInstanceOf(
            IdeHostCompatibilityAdmission.Rejected::class.java,
            policy.admit(candidate.copy(capabilities = listOf("unknown.operation"))),
        )
    }

    @Test
    fun `capability equality rejects a subset and reordered evidence`() {
        val required = baseline.copy(capabilities = listOf("source.read", "diagnostic.check"))
        val exact =
            when (val defined = IdeHostCompatibilityPolicy.define(required)) {
                is Refinement.Refined -> defined.value
                is Refinement.Rejected -> fail("required contract rejected: ${defined.failure}")
            }
        for (capabilities in listOf(listOf("source.read"), required.capabilities.reversed())) {
            val rejected =
                assertInstanceOf(
                    IdeHostCompatibilityAdmission.Rejected::class.java,
                    exact.admit(required.copy(capabilities = capabilities)),
                )
            val failure = assertInstanceOf(IdeHostCompatibilityFailure.Mismatch::class.java, rejected.failure)
            assertEquals(IdeHostCompatibilityField.CAPABILITIES, failure.mismatch.field)
        }
    }

    @Test
    fun `a release line prefix cannot admit malformed build identities`() {
        for (build in listOf("263", "263.*", "263.bad.1", "2630.1.1")) {
            val rejected =
                assertInstanceOf(
                    IdeHostCompatibilityAdmission.Rejected::class.java,
                    policy.admit(baseline.copy(ideBuild = build)),
                )
            assertInstanceOf(IdeHostCompatibilityFailure.Malformed::class.java, rejected.failure)
        }
    }

    private fun assertMismatch(candidate: IdeHostCompatibilityCandidate, field: IdeHostCompatibilityField) {
        val result = assertInstanceOf(IdeHostCompatibilityAdmission.Rejected::class.java, policy.admit(candidate))
        val failure = assertInstanceOf(IdeHostCompatibilityFailure.Mismatch::class.java, result.failure)
        assertEquals(field, failure.mismatch.field)
    }
}
