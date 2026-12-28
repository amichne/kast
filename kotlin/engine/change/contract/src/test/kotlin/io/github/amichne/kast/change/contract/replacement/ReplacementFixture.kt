package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

internal val legacyFetch = key("v1:function:legacy.legacyFetch:(kotlin.String,kotlin.String?)")
internal val fetch = key("v1:function:api.fetch:(api.FetchKey)")
internal val fetchKey = key("v1:constructor:api.FetchKey:(kotlin.String)")

internal val fetchArguments =
    listOf(
        TemplateArgument(
            parameter("key"),
            TemplateValue.Construct(fetchKey, listOf(TemplateHole(parameter("value"), parameter("id")))),
        )
    )

internal val fallbackIsNull = listOf(ArgumentGuard.IsNullLiteral(parameter("fallback")))

internal val fetchSignatures =
    RecipeSignatures(
        old = signature(legacyFetch, "id", "fallback"),
        new = signature(fetch, "key"),
        constructors = listOf(signature(fetchKey, "value")),
    )

/** `legacyFetch(id, null)` becomes `fetch(FetchKey(id))`. */
internal val fetchReplacement: BoundCallReplacement =
    BoundCallReplacement.bind(
            CallReplacementRecipe.admit(
                    old = legacyFetch,
                    new = fetch,
                    guards = fallbackIsNull,
                    arguments = fetchArguments,
                )
                .refined(),
            fetchSignatures,
        )
        .refined()

internal fun key(raw: String): DeclarationKey.Source =
    when (val key = DeclarationKey.parse(raw).refined()) {
        is DeclarationKey.Source -> key
        is DeclarationKey.Library -> error("$key names a library function")
    }

internal fun parameter(raw: String): ParameterName = ParameterName.parse(raw).refined()

internal fun signature(declaration: DeclarationKey.Source, vararg required: String) =
    CallableSignature(declaration, required.map { SignatureParameter(parameter(it), ParameterPresence.REQUIRED) })

/** The range of the first [text] in this source. With [call], it is the first one in the arguments of that call. */
internal fun String.rangeOf(text: String, call: String = ""): ExactDeclarationTextRange {
    val outer = indexOf(call)
    val start = if (call.isEmpty()) indexOf(text) else call.indexOf(text, call.indexOf('('))
    check(outer >= 0 && start >= 0) { "The source has no $text" }
    return ExactDeclarationTextRange.parse(outer + start, outer + start + text.length).refined()
}

/** A call of `legacyFetch` in this source with its two arguments by the order of the source. */
internal fun String.legacyCall(
    call: String,
    id: String,
    fallback: String = "null",
    spelling: NameSpelling = NameSpelling.SHORT,
): ObservedCall =
    ObservedCall(
        expression = rangeOf(call),
        spelling = spelling,
        typeArguments = ObservedTypeArguments.ABSENT,
        arguments =
            listOf(
                ObservedArgument(parameter("id"), rangeOf(id, call), ArgumentForm.OTHER),
                ObservedArgument(
                    parameter("fallback"),
                    rangeOf(fallback, call),
                    if (fallback == "null") ArgumentForm.NULL_LITERAL else ArgumentForm.OTHER,
                ),
            ),
        comments = emptyList(),
    )

internal fun BoundCallReplacement.eligible(call: ObservedCall): EligibleCall =
    when (val decision = eligibility(call)) {
        is CallEligibility.Eligible -> decision.call
        is CallEligibility.Stays -> error("The call stays: ${decision.detail}")
    }

internal fun <Value> Refinement<Value, *>.refined(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("The fixture has an invalid value: $failure")
    }
