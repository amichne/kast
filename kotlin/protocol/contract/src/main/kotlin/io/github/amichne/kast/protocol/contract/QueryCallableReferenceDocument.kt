package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * A callable reference such as `::f` to the subject of a callers question that no caller row credits. The compiler
 * passes it as a function object, so the declaration that encloses it does not call the subject there. [start] is the
 * UTF-16 offset of the reference name in [file].
 */
@Serializable
data class QueryCallableReferenceDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val start: ProtocolOffset,
    val reason: QueryCallableReferenceReasonDocument,
)

/** Why no caller row credits a callable reference: what Kast proved about the function object it creates. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryCallableReferenceReasonDocument {
    /**
     * Kast cannot prove which calls run the function object, so the callers completion stays unproven. [cause] is the
     * graph cause that the completion proof of this reference names.
     */
    @Serializable
    @SerialName("UNPROVEN")
    data class Unproven(val cause: QueryCallbackGraphCauseDocument) : QueryCallableReferenceReasonDocument

    /** The function object is a value that Kast follows to each call that runs it. */
    @Serializable @SerialName("FUNCTION_VALUE") data object FunctionValue : QueryCallableReferenceReasonDocument

    /** A callee that does not inline the parameter receives the function object and runs it. */
    @Serializable @SerialName("INVOKED_BY_CALLEE") data object InvokedByCallee : QueryCallableReferenceReasonDocument

    /** A dependency contract of the callee that receives the function object states how it runs it. */
    @Serializable
    @SerialName("DEPENDENCY_CONTRACT")
    data object DependencyContract : QueryCallableReferenceReasonDocument

    /** The function object is invoked where it is created, as in `(::f)()`. */
    @Serializable @SerialName("INVOKED_IN_PLACE") data object InvokedInPlace : QueryCallableReferenceReasonDocument

    /**
     * A trace follows the reference as a source relationship without a proven flow, so it does not say which calls run
     * the function object.
     */
    @Serializable @SerialName("SOURCE_REFERENCE") data object SourceReference : QueryCallableReferenceReasonDocument
}

/**
 * Every uncredited callable reference of one callers answer, in file and offset order. [total] counts them all;
 * [listed] holds the first of them up to the protocol collection limit, so a reader that lists fewer than [total] knows
 * that it does not list every one.
 */
@Serializable
@ConsistentCopyVisibility
data class QueryCallableReferences
private constructor(val total: ProtocolOffset, val listed: BoundedProtocolList<QueryCallableReferenceDocument>) {
    init {
        require(listed.values.size <= total.value) { "A callable reference summary lists more than its total" }
    }

    companion object {
        val None: QueryCallableReferences = of(emptyList())

        fun of(references: List<QueryCallableReferenceDocument>): QueryCallableReferences {
            val ordered =
                references.distinct().sortedWith(compareBy({ it.file.value }, { it.start.value }, { it.reason.order }))
            return QueryCallableReferences(
                required(ProtocolOffset.parse(ordered.size)),
                required(BoundedProtocolList.create(ordered.take(MAX_PROTOCOL_ITEMS))),
            )
        }
    }
}

private val QueryCallableReferenceReasonDocument.order: Int
    get() =
        when (this) {
            is QueryCallableReferenceReasonDocument.Unproven -> 0
            QueryCallableReferenceReasonDocument.FunctionValue -> 1
            QueryCallableReferenceReasonDocument.InvokedByCallee -> 2
            QueryCallableReferenceReasonDocument.DependencyContract -> 3
            QueryCallableReferenceReasonDocument.InvokedInPlace -> 4
            QueryCallableReferenceReasonDocument.SourceReference -> 5
        }

private fun <Value> required(value: Refinement<Value, *>): Value =
    when (value) {
        is Refinement.Refined -> value.value
        is Refinement.Rejected -> error("A callable reference summary lost its protocol proof: ${value.failure}")
    }
