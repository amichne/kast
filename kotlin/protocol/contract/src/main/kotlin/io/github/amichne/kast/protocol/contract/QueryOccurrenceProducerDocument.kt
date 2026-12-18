package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/** What one occurrence row says about the value its invocation produces: a seed, the reason for none, or nothing. */
sealed interface QueryOccurrenceProducerDocument {
    /** The row is not a value-producing invocation, or its relation does not examine invocations. */
    data object None : QueryOccurrenceProducerDocument

    /** An IMPACT source can trace the invocation's value from this seed unchanged. */
    data class Seed(val seed: QueryImpactProducerDocument) : QueryOccurrenceProducerDocument

    /** The row invokes the subject and produces a value, but Kast issues no seed for it. */
    data class Unavailable(val reason: QueryProducerSeedUnavailableDocument) : QueryOccurrenceProducerDocument
}

/** Why a value-producing invocation in a callers row has no producer seed. */
@Serializable
enum class QueryProducerSeedUnavailableDocument {
    /** Operator or other convention syntax invokes the subject; seeds select call expressions. */
    CONVENTION_CALL,

    /** The call is in Java source; seeds select calls in Kotlin source. */
    JAVA_CALL_SITE,

    /** The call creates an instance through a constructor without a source declaration. */
    CONSTRUCTOR_UNAVAILABLE,

    /** The compiler inlines a callable reference such as `::f` into its inline call; no call expression invokes it. */
    INLINED_CALLABLE_REFERENCE,
}
