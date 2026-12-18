@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * A workspace-declared effect set: finite typed data that states how a callable runs a lambda argument.
 *
 * A set never evaluates expressions. Its rules apply only to a query that selects the set, and an answer that uses a
 * rule names the set, its digest, and the rule.
 */
@Serializable
data class DeclaredEffectSetDocument(
    @SerialName("\$schema")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val schema: CallbackEffectSchemaReferenceDocument? = null,
    val format: CallbackEffectFormatDocument,
    val set: DeclaredEffectSetIdentityDocument,
    @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_CALLBACK_EFFECT_RULES)
    val rules: BoundedProtocolList<CallbackEffectRuleDocument>,
)

/** The checked-in manifest at the workspace root that lists set files by path or glob, relative to that root. */
@Serializable
data class DeclaredEffectSetManifestDocument(
    @SerialName("\$schema")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val schema: CallbackEffectSchemaReferenceDocument? = null,
    val format: CallbackEffectFormatDocument,
    @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_CALLBACK_EFFECT_PATTERNS)
    val files: BoundedProtocolList<DeclaredEffectSetPatternDocument>,
)

@Serializable
data class DeclaredEffectSetIdentityDocument(
    val id: DeclaredEffectSetIdDocument,
    val version: DeclaredEffectSetVersionDocument,
)

/** One rule: how [callable] treats its value parameter at [parameter]. */
@Serializable
data class CallbackEffectRuleDocument(
    val id: CallbackEffectRuleIdDocument,
    val callable: CallbackEffectCallableDocument,
    val parameter: CallbackEffectParameterIndexDocument,
    val effect: CallbackEffectDocument,
)

/**
 * A callable named by its declaring class, object, or package, its name, and its value parameter classifiers. An
 * extension function also names the classifier of its extension [receiver]; a rule without one binds only a function
 * that has no extension receiver, so overloads that differ only by receiver stay distinct. A method of a compiled Java
 * class names its classifiers as Kotlin reads them, such as `kotlin.String` for `java.lang.String`.
 */
@Serializable
data class CallbackEffectCallableDocument(
    val owner: CallbackEffectQualifiedNameDocument,
    val name: CallbackEffectSimpleNameDocument,
    @ProtocolCollectionConstraint(maximumItems = MAX_CALLBACK_EFFECT_PARAMETERS)
    val parameters: BoundedProtocolList<CallbackEffectQualifiedNameDocument>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val receiver: CallbackEffectQualifiedNameDocument? = null,
)

/** A member of the rule's owner, named by its name and value parameter classifiers. */
@Serializable
data class CallbackEffectMemberDocument(
    val name: CallbackEffectSimpleNameDocument,
    @ProtocolCollectionConstraint(maximumItems = MAX_CALLBACK_EFFECT_PARAMETERS)
    val parameters: BoundedProtocolList<CallbackEffectQualifiedNameDocument>,
)

@Serializable
@JsonClassDiscriminator("type")
sealed interface CallbackEffectDocument {
    /** The callable runs the parameter before it returns, as a binary `callsInPlace` contract states. */
    @Serializable
    @SerialName("IN_PLACE")
    data class InPlace(val invocation: CallbackEffectInvocationDocument) : CallbackEffectDocument

    /** The callable stores the parameter, and only [member] of the same owner invokes it. */
    @Serializable
    @SerialName("INVOKED_BY")
    data class InvokedBy(val member: CallbackEffectMemberDocument) : CallbackEffectDocument
}

/** The invocation kinds of an in-place effect. A set cannot declare an unbounded number of invocations. */
@Serializable
enum class CallbackEffectInvocationDocument {
    EXACTLY_ONCE,
    AT_MOST_ONCE,
    AT_LEAST_ONCE,
    UNKNOWN,
}

enum class CallbackEffectPrimitiveFailure {
    INVALID_IDENTIFIER,
    INVALID_NAME,
    NOT_POSITIVE,
    NEGATIVE,
    EMPTY,
    TOO_MANY,
    DUPLICATE,
}

/** Why a document's `format` is not the current format. */
enum class CallbackEffectFormatFailure {
    /** Format 1, which Kast read before 1.0.0. Its files migrate to format 2 by a named change. */
    RETIRED,

    /** A format that no Kast release reads. */
    UNSUPPORTED,
}

/** The one supported document format for both the manifest and a set. Kast 1.x reads only format 2. */
@JvmInline
@Serializable(with = CallbackEffectFormatSerializer::class)
value class CallbackEffectFormatDocument private constructor(val value: Int) {
    companion object {
        val Current = CallbackEffectFormatDocument(CALLBACK_EFFECT_FORMAT)

        fun parse(raw: Int): Refinement<CallbackEffectFormatDocument, CallbackEffectFormatFailure> =
            when (raw) {
                CALLBACK_EFFECT_FORMAT -> Refinement.Refined(Current)
                RETIRED_CALLBACK_EFFECT_FORMAT -> Refinement.Rejected(CallbackEffectFormatFailure.RETIRED)
                else -> Refinement.Rejected(CallbackEffectFormatFailure.UNSUPPORTED)
            }
    }
}

internal object CallbackEffectFormatSerializer :
    RefiningIntSerializer<CallbackEffectFormatDocument>(
        "CallbackEffectFormat",
        CALLBACK_EFFECT_FORMAT.toLong(),
        CALLBACK_EFFECT_FORMAT.toLong(),
    ) {
    override fun raw(value: CallbackEffectFormatDocument): Int = value.value

    override fun refine(raw: Int): Refinement<CallbackEffectFormatDocument, *> = CallbackEffectFormatDocument.parse(raw)
}

/** A set identity, as `--declared-effects` names it. */
@JvmInline
@Serializable(with = DeclaredEffectSetIdSerializer::class)
value class DeclaredEffectSetIdDocument private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<DeclaredEffectSetIdDocument, CallbackEffectPrimitiveFailure> =
            if (CALLBACK_EFFECT_IDENTIFIER.matches(raw)) Refinement.Refined(DeclaredEffectSetIdDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.INVALID_IDENTIFIER)
    }
}

internal object DeclaredEffectSetIdSerializer :
    RefiningStringSerializer<DeclaredEffectSetIdDocument>(
        "DeclaredEffectSetId",
        1,
        CALLBACK_EFFECT_IDENTIFIER_MAX_LENGTH,
        CALLBACK_EFFECT_IDENTIFIER_PATTERN,
    ) {
    override fun raw(value: DeclaredEffectSetIdDocument): String = value.value

    override fun refine(raw: String): Refinement<DeclaredEffectSetIdDocument, *> =
        DeclaredEffectSetIdDocument.parse(raw)
}

/** A rule identity, unique within its set. */
@JvmInline
@Serializable(with = CallbackEffectRuleIdSerializer::class)
value class CallbackEffectRuleIdDocument private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<CallbackEffectRuleIdDocument, CallbackEffectPrimitiveFailure> =
            if (CALLBACK_EFFECT_IDENTIFIER.matches(raw)) Refinement.Refined(CallbackEffectRuleIdDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.INVALID_IDENTIFIER)
    }
}

internal object CallbackEffectRuleIdSerializer :
    RefiningStringSerializer<CallbackEffectRuleIdDocument>(
        "CallbackEffectRuleId",
        1,
        CALLBACK_EFFECT_IDENTIFIER_MAX_LENGTH,
        CALLBACK_EFFECT_IDENTIFIER_PATTERN,
    ) {
    override fun raw(value: CallbackEffectRuleIdDocument): String = value.value

    override fun refine(raw: String): Refinement<CallbackEffectRuleIdDocument, *> =
        CallbackEffectRuleIdDocument.parse(raw)
}

@JvmInline
@Serializable(with = DeclaredEffectSetVersionSerializer::class)
value class DeclaredEffectSetVersionDocument private constructor(val value: Int) {
    companion object {
        fun parse(raw: Int): Refinement<DeclaredEffectSetVersionDocument, CallbackEffectPrimitiveFailure> =
            if (raw > 0) Refinement.Refined(DeclaredEffectSetVersionDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.NOT_POSITIVE)
    }
}

internal object DeclaredEffectSetVersionSerializer :
    RefiningIntSerializer<DeclaredEffectSetVersionDocument>("DeclaredEffectSetVersion", 1, Int.MAX_VALUE.toLong()) {
    override fun raw(value: DeclaredEffectSetVersionDocument): Int = value.value

    override fun refine(raw: Int): Refinement<DeclaredEffectSetVersionDocument, *> =
        DeclaredEffectSetVersionDocument.parse(raw)
}

/** A zero-based value parameter index of the rule's callable. */
@JvmInline
@Serializable(with = CallbackEffectParameterIndexSerializer::class)
value class CallbackEffectParameterIndexDocument private constructor(val value: Int) {
    companion object {
        fun parse(raw: Int): Refinement<CallbackEffectParameterIndexDocument, CallbackEffectPrimitiveFailure> =
            if (raw >= 0) Refinement.Refined(CallbackEffectParameterIndexDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.NEGATIVE)
    }
}

internal object CallbackEffectParameterIndexSerializer :
    RefiningIntSerializer<CallbackEffectParameterIndexDocument>(
        "CallbackEffectParameterIndex",
        0,
        (MAX_CALLBACK_EFFECT_PARAMETERS - 1).toLong(),
    ) {
    override fun raw(value: CallbackEffectParameterIndexDocument): Int = value.value

    override fun refine(raw: Int): Refinement<CallbackEffectParameterIndexDocument, *> =
        CallbackEffectParameterIndexDocument.parse(raw)
}

/** A dot-separated Kotlin qualified name, such as `com.acme.flow.Steps` or `kotlin.Function1`. */
@JvmInline
@Serializable(with = CallbackEffectQualifiedNameSerializer::class)
value class CallbackEffectQualifiedNameDocument private constructor(val value: String) {
    val segments: List<String>
        get() = value.split('.')

    companion object {
        fun parse(raw: String): Refinement<CallbackEffectQualifiedNameDocument, CallbackEffectPrimitiveFailure> =
            if (raw.length <= CALLBACK_EFFECT_NAME_MAX_LENGTH && CALLBACK_EFFECT_QUALIFIED_NAME.matches(raw))
                Refinement.Refined(CallbackEffectQualifiedNameDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.INVALID_NAME)
    }
}

internal object CallbackEffectQualifiedNameSerializer :
    RefiningStringSerializer<CallbackEffectQualifiedNameDocument>(
        "CallbackEffectQualifiedName",
        1,
        CALLBACK_EFFECT_NAME_MAX_LENGTH,
        CALLBACK_EFFECT_QUALIFIED_NAME_PATTERN,
    ) {
    override fun raw(value: CallbackEffectQualifiedNameDocument): String = value.value

    override fun refine(raw: String): Refinement<CallbackEffectQualifiedNameDocument, *> =
        CallbackEffectQualifiedNameDocument.parse(raw)
}

/** One Kotlin identifier, such as a function name. */
@JvmInline
@Serializable(with = CallbackEffectSimpleNameSerializer::class)
value class CallbackEffectSimpleNameDocument private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<CallbackEffectSimpleNameDocument, CallbackEffectPrimitiveFailure> =
            if (raw.length <= CALLBACK_EFFECT_NAME_MAX_LENGTH && CALLBACK_EFFECT_SIMPLE_NAME.matches(raw))
                Refinement.Refined(CallbackEffectSimpleNameDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.INVALID_NAME)
    }
}

internal object CallbackEffectSimpleNameSerializer :
    RefiningStringSerializer<CallbackEffectSimpleNameDocument>(
        "CallbackEffectSimpleName",
        1,
        CALLBACK_EFFECT_NAME_MAX_LENGTH,
        CALLBACK_EFFECT_SIMPLE_NAME_PATTERN,
    ) {
    override fun raw(value: CallbackEffectSimpleNameDocument): String = value.value

    override fun refine(raw: String): Refinement<CallbackEffectSimpleNameDocument, *> =
        CallbackEffectSimpleNameDocument.parse(raw)
}

/** The `$schema` value an author's editor validates against. Kast never fetches it. */
@JvmInline
@Serializable(with = CallbackEffectSchemaReferenceSerializer::class)
value class CallbackEffectSchemaReferenceDocument private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<CallbackEffectSchemaReferenceDocument, CallbackEffectPrimitiveFailure> =
            if (raw.isNotEmpty() && raw.length <= CALLBACK_EFFECT_SCHEMA_MAX_LENGTH)
                Refinement.Refined(CallbackEffectSchemaReferenceDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.EMPTY)
    }
}

internal object CallbackEffectSchemaReferenceSerializer :
    RefiningStringSerializer<CallbackEffectSchemaReferenceDocument>(
        "CallbackEffectSchemaReference",
        1,
        CALLBACK_EFFECT_SCHEMA_MAX_LENGTH,
    ) {
    override fun raw(value: CallbackEffectSchemaReferenceDocument): String = value.value

    override fun refine(raw: String): Refinement<CallbackEffectSchemaReferenceDocument, *> =
        CallbackEffectSchemaReferenceDocument.parse(raw)
}

/**
 * One manifest entry: a workspace-relative path or glob, as written. Ingress classifies it; decoding admits any
 * non-empty text so that a path outside the workspace stays a named failure instead of a malformed document.
 */
@JvmInline
@Serializable(with = DeclaredEffectSetPatternSerializer::class)
value class DeclaredEffectSetPatternDocument private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<DeclaredEffectSetPatternDocument, CallbackEffectPrimitiveFailure> =
            if (raw.isNotEmpty() && raw.length <= CALLBACK_EFFECT_PATTERN_MAX_LENGTH)
                Refinement.Refined(DeclaredEffectSetPatternDocument(raw))
            else Refinement.Rejected(CallbackEffectPrimitiveFailure.EMPTY)
    }
}

internal object DeclaredEffectSetPatternSerializer :
    RefiningStringSerializer<DeclaredEffectSetPatternDocument>(
        "DeclaredEffectSetPattern",
        1,
        CALLBACK_EFFECT_PATTERN_MAX_LENGTH,
    ) {
    override fun raw(value: DeclaredEffectSetPatternDocument): String = value.value

    override fun refine(raw: String): Refinement<DeclaredEffectSetPatternDocument, *> =
        DeclaredEffectSetPatternDocument.parse(raw)
}

const val CALLBACK_EFFECT_MANIFEST_FILE = "kast-declared-effects.json"

/** The manifest name before 1.0.0. Kast refuses a workspace that still holds it and names the migration. */
const val LEGACY_CALLBACK_EFFECT_MANIFEST_FILE = "kast-packs.json"
const val MAX_CALLBACK_EFFECT_RULES = 1_000
const val MAX_CALLBACK_EFFECT_PATTERNS = 100
const val MAX_DECLARED_EFFECT_SETS = 100
const val MAX_CALLBACK_EFFECT_PARAMETERS = 255
const val MAX_CALLBACK_EFFECT_DOCUMENT_BYTES = 1_048_576L

private const val CALLBACK_EFFECT_FORMAT = 2
private const val RETIRED_CALLBACK_EFFECT_FORMAT = 1
private const val CALLBACK_EFFECT_IDENTIFIER_PATTERN = "^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$"
private const val CALLBACK_EFFECT_IDENTIFIER_MAX_LENGTH = 128
private const val CALLBACK_EFFECT_SIMPLE_NAME_PATTERN = "^[A-Za-z_][A-Za-z0-9_]*$"
private const val CALLBACK_EFFECT_QUALIFIED_NAME_PATTERN = "^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$"
private const val CALLBACK_EFFECT_NAME_MAX_LENGTH = 1_024
private const val CALLBACK_EFFECT_SCHEMA_MAX_LENGTH = 2_048
private const val CALLBACK_EFFECT_PATTERN_MAX_LENGTH = 1_024
private val CALLBACK_EFFECT_IDENTIFIER = Regex(CALLBACK_EFFECT_IDENTIFIER_PATTERN)
private val CALLBACK_EFFECT_SIMPLE_NAME = Regex(CALLBACK_EFFECT_SIMPLE_NAME_PATTERN)
private val CALLBACK_EFFECT_QUALIFIED_NAME = Regex(CALLBACK_EFFECT_QUALIFIED_NAME_PATTERN)
