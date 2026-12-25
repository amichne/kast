package io.github.amichne.kast.workspace.gradle.android

/** A variant as the build declares it: one build type and one flavor of each dimension. */
internal class DeclaredVariant(val name: AndroidVariantName, val qualifiers: Set<VariantQualifier>)

/** The name of a build type or of a product flavor. */
internal data class VariantQualifier(val value: String)

/** The build types and flavors that the build marks as its defaults. */
internal class VariantDefaults(val buildTypes: Set<VariantQualifier>, val flavors: Set<VariantQualifier>)

internal sealed interface VariantRequest {
    /** No imported project depends on this one. */
    object Unrequested : VariantRequest

    /** An imported project resolved this one to the variant with [qualifiers]. */
    class Resolved(val qualifiers: Set<VariantQualifier>) : VariantRequest
}

internal sealed interface VariantSelection {
    object NoVariant : VariantSelection

    class Chosen(val variant: AndroidVariantName) : VariantSelection
}

/**
 * Choose the variant that a consumer already resolved, or the variant that the build prefers. The order is the marked
 * default build type (`debug` when the build marks none), then the marked default flavors, then the name. The name
 * makes the choice the same on each import.
 */
internal fun selectVariant(
    variants: Collection<DeclaredVariant>,
    defaults: VariantDefaults,
    request: VariantRequest,
): VariantSelection {
    val candidates =
        when (request) {
            VariantRequest.Unrequested -> variants
            is VariantRequest.Resolved -> variants.filter { it.qualifiers == request.qualifiers }.ifEmpty { variants }
        }
    val buildTypes = defaults.buildTypes.ifEmpty { setOf(VariantQualifier("debug")) }
    val preferred =
        candidates.minWithOrNull(
            compareBy(
                { variant -> variant.qualifiers.none { it in buildTypes } },
                { variant -> variant.qualifiers.count { it !in buildTypes && it !in defaults.flavors } },
                { variant -> variant.name.value },
            )
        )
    return if (preferred == null) VariantSelection.NoVariant else VariantSelection.Chosen(preferred.name)
}
