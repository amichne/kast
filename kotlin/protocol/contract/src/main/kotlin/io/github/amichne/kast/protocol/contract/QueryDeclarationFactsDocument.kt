package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `OPEN`, `ABSTRACT` and `SEALED` mean that the source writes the keyword. A `MODALITY` predicate and the `modality`
 * fact give the result after compiler plugins.
 */
@Serializable
enum class QueryModifierDocument {
    ABSTRACT,
    ACTUAL,
    CONST,
    DATA,
    EXPECT,
    EXTERNAL,
    INFIX,
    INLINE,
    OPEN,
    OPERATOR,
    OVERRIDE,
    SEALED,
    SUSPEND,
    VALUE,
}

@Serializable
enum class QueryModalityDocument {
    ABSTRACT,
    FINAL,
    OPEN,
    SEALED,
}

@Serializable
enum class QueryTypePositionDocument {
    RECEIVER,
    PARAMETER,
    RETURN,
}

/**
 * A part that a declaration can have none of. `MODIFIER` means the values of [QueryModifierDocument], so another
 * keyword, such as `lateinit` or a visibility, does not count.
 */
@Serializable
enum class QueryAbsentFactDocument {
    ANNOTATION,
    MODIFIER,
    RECEIVER,
    CONTEXT_PARAMETER,
}

/** The compiler facts of one declaration that the predicates select on. */
@Serializable
data class QueryDeclarationFactsDocument(
    val annotations: QueryAnnotationsDocument,
    @ProtocolCollectionConstraint(uniqueItems = true) val modifiers: BoundedProtocolList<QueryModifierDocument>,
    val modality: QueryModalityFactDocument,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val types: QueryDeclarationTypesDocument? = null,
)

/** Qualified class names. `INCOMPLETE` means that the compiler did not resolve another annotation. */
@Serializable
data class QueryAnnotationsDocument(
    val resolution: QueryAnnotationResolutionDocument,
    @ProtocolCollectionConstraint(uniqueItems = true) val names: BoundedProtocolList<ProtocolText>,
)

@Serializable
enum class QueryAnnotationResolutionDocument {
    COMPLETE,
    INCOMPLETE,
}

/** The effective modality, or the reason that the read cannot state it. */
@Serializable
enum class QueryModalityFactDocument {
    ABSTRACT,
    FINAL,
    OPEN,
    SEALED,
    PLUGIN_NOT_APPLIED,
}

/** Types in Kotlin notation with qualified names. A class, an enum entry and a type alias have none of them. */
@Serializable
data class QueryDeclarationTypesDocument(
    /** The types of the context parameters in parentheses. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val context: ProtocolText? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val receiver: ProtocolText? = null,
    /**
     * The whole list, which a `PARAMETERS` predicate accepts, such as `<T : kotlin.Number>(T)`. The part in `<...>` has
     * the type parameters of the function and each other one that the list uses. A property has no list.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val parameters: ProtocolText? = null,
    @SerialName("return") val result: ProtocolText,
)

/** Why the facts of one declaration do not decide a predicate or do not fill the `facts` field. */
@Serializable
enum class QueryFactsFailureDocument {
    ANNOTATION_UNRESOLVED,
    TYPE_UNRESOLVED,
    TYPE_PARAMETERS_UNDECIDED,
    MODALITY_PLUGIN_NOT_APPLIED,
    WORKSPACE_NOT_READY,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    SCOPE_REJECTED,
    WORKSPACE_INDEX_UNAVAILABLE,
    NATIVE_FAILURE,
    STALE_LOCATION,
    OUTSIDE_SCOPE,
    AMBIGUOUS_DECLARATION,
    UNSUPPORTED_DECLARATION,
    COMPILER_IDENTITY_UNAVAILABLE,
    DECLARATION_MOVED_OR_CHANGED,
    COMPILER_CONTRACT_VIOLATION,
}
