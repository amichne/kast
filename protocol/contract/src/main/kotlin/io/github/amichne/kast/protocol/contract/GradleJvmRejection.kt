package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/** Detached evidence from the Host's wrapper-specific JDK selection. A home path never enters this document. */
@Serializable data class GradleJvmRejection(val reason: GradleJvmRejectionReason, val source: GradleJvmSource)

@Serializable
enum class GradleJvmSource {
    GRADLE_PROPERTY,
    LOCAL_PROPERTY,
    DISCOVERY,
}

@Serializable
enum class GradleJvmRejectionReason {
    DECLARED_HOME_INVALID,
    DECLARED_JAVA_UNSUPPORTED,
    NO_COMPATIBLE_LOCAL_JDK,
    AMBIGUOUS_SDK_REGISTRATION,
    SDK_NAME_CONFLICT,
    HOME_NOT_INSPECTED,
}
