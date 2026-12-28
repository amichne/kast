package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

internal enum class QueryParameterNameFailure {
    MALFORMED
}

/** The name of an open value in a query file. It is short and plain, so a diagnostic can repeat it. */
@Serializable(with = QueryParameterNameSerializer::class)
@JvmInline
internal value class QueryParameterName private constructor(val value: String) {
    companion object {
        private val syntax = Regex("[A-Za-z][A-Za-z0-9_-]{0,40}")

        fun parse(raw: String): Refinement<QueryParameterName, QueryParameterNameFailure> =
            if (syntax.matches(raw)) Refinement.Refined(QueryParameterName(raw))
            else Refinement.Rejected(QueryParameterNameFailure.MALFORMED)
    }
}

internal object QueryParameterNameSerializer : KSerializer<QueryParameterName> {
    override val descriptor = PrimitiveSerialDescriptor("QueryParameterName", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: QueryParameterName) = encoder.encodeString(value.value)

    override fun deserialize(decoder: Decoder): QueryParameterName =
        when (val parsed = QueryParameterName.parse(decoder.decodeString())) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> throw SerializationException("Malformed query parameter name")
        }
}

/** The values that `--bind NAME=VALUE` gives to the parameters of one query file. */
@ConsistentCopyVisibility
internal data class QueryParameterBindings private constructor(val values: Map<QueryParameterName, String>) {
    companion object {
        val none = QueryParameterBindings(emptyMap())

        fun parse(arguments: List<String>): Refinement<QueryParameterBindings, PublicCliArgumentFailure> {
            val values = linkedMapOf<QueryParameterName, String>()
            for (argument in arguments) {
                val value = argument.substringAfter(SEPARATOR, missingDelimiterValue = "")
                if (value.isEmpty()) return PublicCliFlag.BIND.invalidValue()
                val name =
                    when (val parsed = QueryParameterName.parse(argument.substringBefore(SEPARATOR))) {
                        is Refinement.Refined -> parsed.value
                        is Refinement.Rejected -> return PublicCliFlag.BIND.invalidValue()
                    }
                if (values.put(name, value) != null)
                    return PublicCliFlag.BIND.conflicts(PublicCliCombination.BIND_ONCE_PER_PARAMETER)
            }
            return Refinement.Refined(QueryParameterBindings(values))
        }

        private const val SEPARATOR = '='
    }
}
