package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.CapabilityMarker
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** The JVM permits no function with more parameters. */
const val MAX_CALL_PARAMETERS: Int = 255

/**
 * `call-replacement.plan` shows what [recipe] does to each use of its old function in the workspace. It writes no file.
 * Each call in [waived] stays, whatever the recipe says about it.
 */
@Serializable
data class CallReplacementPlanRequest(
    val recipe: CallReplacementRecipeDocument,
    @ProtocolCollectionConstraint(uniqueItems = true) val waived: BoundedProtocolList<WaivedCallDocument>,
) : OperationRequest

/**
 * One call that a waiver accepts. [call] is the issued reference of the occurrence, so it has a meaning only for the
 * source in which Kast found the call.
 */
@Serializable data class WaivedCallDocument(val call: ProtocolText, val waiver: RuleWaiverTerms)

/**
 * One rule that replaces calls of [old].
 *
 * A call that meets each condition of [conditions] becomes a call of [new] with [arguments]. Each other use stays, and
 * the answer gives the reason. Each parameter of [old] needs a condition or one use in [arguments].
 */
@Serializable
data class CallReplacementRecipeDocument(
    val old: DeclarationKeyDocument,
    val new: DeclarationKeyDocument,
    @SerialName("when")
    @ProtocolCollectionConstraint(maximumItems = MAX_CALL_PARAMETERS, uniqueItems = true)
    val conditions: BoundedProtocolList<CallArgumentConditionDocument>,
    @ProtocolCollectionConstraint(maximumItems = MAX_CALL_PARAMETERS, uniqueItems = true)
    val arguments: BoundedProtocolList<CallArgumentDocument>,
)

/** What the source of a call must show before the recipe changes it. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface CallArgumentConditionDocument {
    /** The call passes the literal `null` to [parameter]. The new call drops it, because a literal has no effect. */
    @Serializable
    @SerialName("ARGUMENT_IS_NULL_LITERAL")
    data class ArgumentIsNullLiteral(val parameter: ProtocolText) : CallArgumentConditionDocument
}

/** What the new call passes to [parameter]. */
@Serializable data class CallArgumentDocument(val parameter: ProtocolText, val value: CallArgumentValueDocument)

@Serializable
@JsonClassDiscriminator("type")
sealed interface CallArgumentValueDocument {
    /** The source text that the old call passes to its parameter [of]. */
    @Serializable @SerialName("ARGUMENT") data class Argument(val of: ProtocolText) : CallArgumentValueDocument

    /** A new instance that [constructor] makes from arguments of the old call. */
    @Serializable
    @SerialName("CONSTRUCT")
    data class Construct(
        val constructor: DeclarationKeyDocument,
        @ProtocolCollectionConstraint(maximumItems = MAX_CALL_PARAMETERS, uniqueItems = true)
        val arguments: BoundedProtocolList<ConstructorArgumentDocument>,
    ) : CallArgumentValueDocument
}

/** The constructor parameter [parameter] takes the source text that the old call passes to its parameter [of]. */
@Serializable data class ConstructorArgumentDocument(val parameter: ProtocolText, val of: ProtocolText)

/**
 * The partition of each use of the old function: [selected] is [changed] plus [residue], and [reasons] counts the
 * residue. A reference in [nameOnly] is no use, so no count holds it.
 */
@Serializable
data class CallReplacementPlanResult(
    /** The counts in one line, such as `412 selected = 397 changed + 15 residue`. */
    val summary: ProtocolText,
    @ProtocolIntegerConstraint(minimum = 0) val selected: Int,
    @ProtocolIntegerConstraint(minimum = 0) val changed: Int,
    @ProtocolIntegerConstraint(minimum = 0) val residue: Int,
    val reasons: BoundedProtocolList<CallReplacementReasonCountDocument>,
    val changes: BoundedProtocolList<CallReplacementChangeDocument>,
    val unchanged: BoundedProtocolList<CallReplacementResidueDocument>,
    @SerialName("name_only") val nameOnly: BoundedProtocolList<CallReplacementNameDocument>,
) : OperationResult {
    init {
        require(changes.values.size == changed && unchanged.values.size == residue && selected == changed + residue)
        require(reasons.values.sumOf { it.count } == residue)
    }

    companion object {
        fun of(
            changes: BoundedProtocolList<CallReplacementChangeDocument>,
            unchanged: BoundedProtocolList<CallReplacementResidueDocument>,
            nameOnly: BoundedProtocolList<CallReplacementNameDocument>,
            summary: ProtocolText,
        ): CallReplacementPlanResult {
            val counts = unchanged.values.groupingBy { it.reason }.eachCount()
            return CallReplacementPlanResult(
                summary = summary,
                selected = changes.values.size + unchanged.values.size,
                changed = changes.values.size,
                residue = unchanged.values.size,
                reasons =
                    BoundedProtocolList.create(
                            CallReplacementReasonDocument.entries.mapNotNull { reason ->
                                counts[reason]?.let { CallReplacementReasonCountDocument(reason, it) }
                            }
                        )
                        .refinedOrDefect(),
                changes = changes,
                unchanged = unchanged,
                nameOnly = nameOnly,
            )
        }
    }
}

@Serializable
data class CallReplacementReasonCountDocument(
    val reason: CallReplacementReasonDocument,
    @ProtocolIntegerConstraint(minimum = 1) val count: Int,
)

/**
 * The place of one use. [line] starts at one. The offsets count characters from the start of the file, and each line
 * end counts as one character, also when the file writes it as two.
 */
@Serializable
data class CallReplacementSiteDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    @ProtocolIntegerConstraint(minimum = 1) val line: Int,
    val start: ProtocolOffset,
    val end: ProtocolOffset,
)

/** [after] replaces the text [before]. */
@Serializable
data class CallReplacementChangeDocument(
    val site: CallReplacementSiteDocument,
    val before: ProtocolText,
    val after: ProtocolText,
    val placement: CallReplacementPlacementDocument,
)

@Serializable
enum class CallReplacementPlacementDocument {
    /** No other changed call holds this one. */
    OUTER,
    /** An argument of another changed call holds this one, and the new text of that call already holds this change. */
    INSIDE_CHANGED_CALL,
}

/** One use that stays, with its source text. A use that stays for a waiver has the terms of that [waiver]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CallReplacementResidueDocument(
    val site: CallReplacementSiteDocument,
    val text: ProtocolText,
    val reason: CallReplacementReasonDocument,
    val detail: CallReplacementDetailDocument,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val waiver: RuleWaiverTerms? = null,
) {
    init {
        require((reason == CallReplacementReasonDocument.WAIVED) == (waiver != null))
    }
}

/** An import, a documentation link or a label with the name of the old function. The plan does not change it. */
@Serializable
data class CallReplacementNameDocument(
    val kind: CallReplacementNameKindDocument,
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val start: ProtocolOffset,
)

@Serializable
enum class CallReplacementNameKindDocument {
    IMPORT,
    DOCUMENTATION,
    LABEL,
}

@Serializable
enum class CallReplacementReasonDocument {
    /** The use does not meet a condition of the recipe. */
    PRECONDITION_FALSE,
    /** Kast cannot show whether the use meets each condition of the recipe. */
    PRECONDITION_UNKNOWN,
    /** The new text has another meaning at this place, or the source loses a part that the recipe does not name. */
    CONFLICT,
    /** A tool writes the file, so a change in it does not last. */
    GENERATED_SOURCE,
    /** The compiler reads the changed file, and the result is not the one that the recipe promises. */
    POSTCONDITION_FAILED,
    /** A person accepts the call until a date, so the recipe does not decide it. */
    WAIVED,
}

/** The one cause behind the reason. */
@Serializable
enum class CallReplacementDetailDocument {
    /** The function is used as a value, as in `::old`, so no call exists. */
    CALLABLE_REFERENCE,
    /** Java source calls the function. The recipe writes Kotlin. */
    JAVA_SOURCE,
    ARGUMENT_NOT_NULL_LITERAL,
    /** The call writes type arguments, and the recipe says nothing about them. */
    TYPE_ARGUMENTS,
    /** Named arguments give the call another order of evaluation than the new call has. */
    EVALUATION_ORDER,
    /** The call uses the default value of a parameter that the recipe reads. */
    ARGUMENT_OMITTED,
    /** The compiler does not resolve the call, or it does not map an argument to a parameter. */
    CALL_UNRESOLVED,
    /** The use is neither a call nor another form that Kast knows. */
    USE_NOT_RECOGNIZED,
    /** The imported model does not say whether a tool writes the file. */
    SOURCE_ROOT_UNKNOWN,
    /** At this place the name of the new function or constructor selects another declaration, also when qualified. */
    NAME_CAPTURED,
    /** The call holds a comment outside the arguments that stay. */
    COMMENT_LOST,
    /** The new function or the class of a constructor in the recipe holds the call. */
    INSIDE_REPLACEMENT,
    GENERATED_SOURCE_ROOT,
    /** The compiler does not resolve the new call. */
    REPLACEMENT_UNRESOLVED,
    /** The compiler does not show that the new call has the type of the old call. */
    RESULT_TYPE_DIFFERS,
    /** The compiler does not show that each argument keeps its type. */
    ARGUMENT_TYPE_DIFFERS,
    /** The change gives the file a new compiler error in or near the call. */
    COMPILER_ERROR,
    /** The change moves a name in or near the call to another declaration. */
    BINDING_MOVED,
    /** The change gives an expression or a declaration near the call another type. */
    NEARBY_TYPE_DIFFERS,
    /** The changes of the file did not reach a combination that passes each check. */
    NOT_SETTLED,
    /** A waiver in the baseline of a rule accepts the call. */
    RULE_WAIVER,
}

/** The shape of the operation needs this type. No run gives it, because an incomplete selection rejects the plan. */
@Serializable
enum class CallReplacementPlanQualification : OperationQualification {
    SELECTION_INCOMPLETE
}

/** Why no plan exists. Kast gives no partial plan. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface CallReplacementPlanRejection : OperationRejection {
    /** The recipe has no meaning for [declaration], whatever the source contains. */
    @Serializable
    @SerialName("RECIPE")
    data class Recipe(
        val problem: CallReplacementRecipeProblemDocument,
        val declaration: DeclarationKeyDocument,
        /** The parameter that the problem is about. A problem of the whole declaration has none. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) val parameter: ProtocolText? = null,
    ) : CallReplacementPlanRejection

    /** The key does not select exactly one declaration. The fields have the meaning of the same `query run` failure. */
    @Serializable
    @SerialName("DECLARATION_KEY")
    data class DeclarationKey(
        val key: DeclarationKeyDocument,
        val reason: DeclarationKeyRejectionReason,
        val candidates: BoundedProtocolList<DeclarationKeyCandidateDocument>,
        @ProtocolIntegerConstraint(minimum = 0) @SerialName("omitted_candidates") val omittedCandidates: Int,
    ) : CallReplacementPlanRejection

    /** A recipe cannot name what a call of [declaration] needs. */
    @Serializable
    @SerialName("DECLARATION_UNSUPPORTED")
    data class DeclarationUnsupported(
        val declaration: DeclarationKeyDocument,
        val shape: UnsupportedDeclarationShapeDocument,
    ) : CallReplacementPlanRejection

    /** Kast did not prove that it found each use, so a use could stay without a reason. */
    @Serializable
    @SerialName("SELECTION_INCOMPLETE")
    data class SelectionIncomplete(
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val limitations: BoundedProtocolList<RelationLimitationDocument>,
        /** Where the search left something out. A limit of the whole search, such as a full answer, has no place. */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("omission_samples")
        val omissionSamples: QueryOmissionSamplesDocument = QueryOmissionSamplesDocument.None,
    ) : CallReplacementPlanRejection

    /** Source that the IDE did not import can hold a use. */
    @Serializable
    @SerialName("SOURCE_ROOTS_NOT_IMPORTED")
    data class SourceRootsNotImported(
        @SerialName("unimported_source_roots") val unimportedSourceRoots: QueryUnimportedSourceRootsDocument
    ) : CallReplacementPlanRejection

    @Serializable
    @SerialName("READ")
    data class Read(val reason: CallReplacementReadFailureDocument) : CallReplacementPlanRejection
}

@Serializable
enum class CallReplacementRecipeProblemDocument {
    /** A library declares the function, and a recipe names only functions and constructors of the source. */
    NOT_IN_SOURCE,
    /** The old or the new declaration is not a function. */
    NOT_A_FUNCTION,
    /** The key of a constructed value names no constructor. */
    NOT_A_CONSTRUCTOR,
    /** The old and the new function are the same declaration. */
    SAME_FUNCTION,
    /** The declaration has no parameter with this name. */
    UNKNOWN_PARAMETER,
    /** The recipe passes two values to one parameter, or states two conditions for it. */
    PARAMETER_REPEATED,
    /** The recipe uses an argument of the old call twice, so the new call would evaluate it twice. */
    ARGUMENT_USED_TWICE,
    /** The recipe neither uses an argument of the old call nor states the literal that permits its removal. */
    ARGUMENT_DROPPED,
    /** The recipe passes nothing to a parameter that has no default value. */
    PARAMETER_MISSING,
}

@Serializable
enum class UnsupportedDeclarationShapeDocument {
    NOT_KOTLIN_SOURCE,
    /** A class or another function holds the function, so a call can need an instance that the recipe does not name. */
    NOT_TOP_LEVEL,
    EXTENSION,
    CONTEXT_PARAMETERS,
    VARIABLE_ARGUMENTS,
    /** The constructor belongs to an inner class, so a call needs an instance of the outer class. */
    INNER_CLASS,
}

@Serializable
enum class CallReplacementReadFailureDocument {
    /** The project is closed, or the IDE reads its files. */
    PROJECT_UNAVAILABLE,
    /** The workspace changed during the run. Run the command again. */
    WORKSPACE_CHANGED,
    /** The compiler stopped with a failure. */
    COMPILER_UNAVAILABLE,
    /** Kast could not start the search for the uses. */
    SEARCH_REJECTED,
}

interface CallReplacementPlanCapability : CapabilityMarker
