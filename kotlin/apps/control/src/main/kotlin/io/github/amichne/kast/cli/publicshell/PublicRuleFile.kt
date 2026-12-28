package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.coordinator.query.PublicToolExample
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DirectCallTarget
import io.github.amichne.kast.protocol.contract.DirectCallTargetFailure
import io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint
import io.github.amichne.kast.protocol.contract.ProtocolStringConstraint
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The format of a rule file. A later format gets the next number, and this Kast then refuses the file. */
internal const val RULE_FILE_FORMAT = 1

/** A committed rule: one constraint that a check proves, finds violated or leaves open on the current source. */
@Serializable
internal data class RuleFileDocument(
    val type: RuleFileType,
    @ProtocolIntegerConstraint(minimum = 1, maximum = 1) val format: Int,
    @ProtocolStringConstraint(pattern = RULE_ID_PATTERN) val id: String,
    val constraint: RuleConstraintDocument,
)

@Serializable
internal enum class RuleFileType {
    RULE_FILE
}

@Serializable
internal sealed interface RuleConstraintDocument {
    /** No source in [scope] calls the function that [target] names. */
    @Serializable
    @SerialName("NO_DIRECT_CALLS")
    data class NoDirectCalls(val target: RuleTargetDocument, val scope: RuleScopeDocument) : RuleConstraintDocument
}

/** The value of a KEY field. [scope] selects one declaration when several source sets declare the same key. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class RuleTargetDocument(
    @SerialName("declaration_key") val declarationKey: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val scope: RuleTargetScopeDocument? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class RuleTargetScopeDocument(
    val directory: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("source_set") val sourceSet: String? = null,
)

/**
 * The source that a rule covers. It takes one source set at most, because Kast does not report an unknown name beside a
 * known one, and a rule must not pass over source that its author expected it to read.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class RuleScopeDocument(
    /** Relative to the workspace root, with its subdirectories. `.` is the whole workspace. */
    val directory: String,
    @SerialName("source_policy") val sourcePolicy: CliSourcePolicy,
    @SerialName("generated_sources") val generatedSources: CliGeneratedSources,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("source_set") val sourceSet: String? = null,
)

/** Why a file is not a rule that Kast can check. */
internal sealed interface RuleFileFailure : PublicCliInputFailure {
    data class Unread(val reason: PublicInputReadFailure) : RuleFileFailure

    data object Malformed : RuleFileFailure

    data class UnsupportedFormat(val format: Int) : RuleFileFailure

    data object InvalidId : RuleFileFailure

    data class Target(val reason: DirectCallTargetFailure) : RuleFileFailure

    /** The rule is correct, but it is about another function than the call replacement. */
    data object OtherFunction : RuleFileFailure
}

/** The name of a rule. It is short and plain, so a report and a diagnostic can repeat it. */
@JvmInline
internal value class RuleId private constructor(val value: String) {
    companion object {
        private val syntax = Regex(RULE_ID_PATTERN)

        fun parse(raw: String): Refinement<RuleId, RuleFileFailure> =
            if (syntax.matches(raw)) Refinement.Refined(RuleId(raw)) else Refinement.Rejected(RuleFileFailure.InvalidId)
    }
}

/** A rule that a check can decide: its target is a function whose direct calls are all references. */
internal data class Rule(val id: RuleId, val constraint: RuleConstraint)

internal sealed interface RuleConstraint {
    val document: RuleConstraintDocument

    /** The key of the declaration that the constraint is about. */
    val targetKey: DeclarationKeyDocument

    data class NoDirectCalls(
        val target: DirectCallTarget,
        override val document: RuleConstraintDocument.NoDirectCalls,
    ) : RuleConstraint {
        override val targetKey: DeclarationKeyDocument
            get() = target.key
    }
}

/** Read before the whole file, so that a later format is named as such and not as a malformed file. */
@Serializable private data class RuleFileHeader(val type: RuleFileType, @SerialName("format") val version: Int)

internal fun admitRuleFile(file: JsonObject): Refinement<Rule, RuleFileFailure> {
    val header =
        when (val read = decodeRule(headerJson, RuleFileHeader.serializer(), file)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    if (header.version != RULE_FILE_FORMAT)
        return Refinement.Rejected(RuleFileFailure.UnsupportedFormat(header.version))
    val document =
        when (val read = decodeRule(Json, RuleFileDocument.serializer(), file)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    val id =
        when (val parsed = RuleId.parse(document.id)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    return when (val constraint = admitConstraint(document.constraint)) {
        is Refinement.Rejected -> constraint
        is Refinement.Refined -> Refinement.Refined(Rule(id, constraint.value))
    }
}

private fun admitConstraint(document: RuleConstraintDocument): Refinement<RuleConstraint, RuleFileFailure> =
    when (document) {
        is RuleConstraintDocument.NoDirectCalls ->
            when (val target = DirectCallTarget.parse(document.target.declarationKey)) {
                is Refinement.Rejected -> Refinement.Rejected(RuleFileFailure.Target(target.failure))
                is Refinement.Refined -> Refinement.Refined(RuleConstraint.NoDirectCalls(target.value, document))
            }
    }

internal fun <Document> decodeRule(
    json: Json,
    serializer: DeserializationStrategy<Document>,
    file: JsonObject,
): Refinement<Document, RuleFileFailure> =
    try {
        Refinement.Refined(json.decodeFromJsonElement(serializer, file))
    } catch (_: SerializationException) {
        Refinement.Rejected(RuleFileFailure.Malformed)
    }

/** Reads the type and the format of a file before its other fields. */
internal val headerJson = Json { ignoreUnknownKeys = true }

internal const val RULE_ID_PATTERN = "^[a-z][a-z0-9-]{0,99}$"

/** The example that `kast describe rule.check --section examples` prints. */
internal fun ruleFileExample(): PublicToolExample =
    PublicToolExample(
        "No production source calls one overload of refund.",
        Json.encodeToJsonElement(
            RuleFileDocument.serializer(),
            RuleFileDocument(
                type = RuleFileType.RULE_FILE,
                format = RULE_FILE_FORMAT,
                id = "no-direct-refund",
                constraint =
                    RuleConstraintDocument.NoDirectCalls(
                        target = RuleTargetDocument("v1:function:shop.orders.refund:(shop.orders.Order)"),
                        scope =
                            RuleScopeDocument(
                                directory = ".",
                                sourcePolicy = CliSourcePolicy.PRODUCTION_ONLY,
                                generatedSources = CliGeneratedSources.INCLUDE,
                            ),
                    ),
            ),
        ),
    )
