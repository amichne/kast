package io.github.amichne.kast.workspace.gradle.android

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AndroidVariantSelectionTest {
    private fun variant(name: String, vararg qualifiers: String) =
        DeclaredVariant(AndroidVariantName(name), qualifiers.map(::VariantQualifier).toSet())

    private fun defaults(buildTypes: Set<String> = emptySet(), flavors: Set<String> = emptySet()) =
        VariantDefaults(buildTypes.map(::VariantQualifier).toSet(), flavors.map(::VariantQualifier).toSet())

    private fun chosen(
        variants: List<DeclaredVariant>,
        defaults: VariantDefaults = defaults(),
        request: VariantRequest = VariantRequest.Unrequested,
    ): String =
        when (val selection = selectVariant(variants, defaults, request)) {
            VariantSelection.NoVariant -> "no variant"
            is VariantSelection.Chosen -> selection.variant.value
        }

    private val flavored =
        listOf(
            variant("prodRelease", "release", "prod"),
            variant("prodDebug", "debug", "prod"),
            variant("demoRelease", "release", "demo"),
            variant("demoDebug", "debug", "demo"),
        )

    @Test
    fun `a build without marked defaults gets debug and the first flavor by name`() {
        assertEquals("demoDebug", chosen(flavored))
        assertEquals("demoDebug", chosen(flavored.reversed()))
    }

    @Test
    fun `the marked defaults of the build win over the name`() {
        assertEquals("prodRelease", chosen(flavored, defaults(setOf("release"), setOf("prod"))))
        assertEquals("prodDebug", chosen(flavored, defaults(flavors = setOf("prod"))))
    }

    @Test
    fun `a consumer decides the variant of its dependency`() {
        val request = VariantRequest.Resolved(setOf("prod", "release").map(::VariantQualifier).toSet())
        assertEquals("prodRelease", chosen(flavored, defaults(flavors = setOf("demo")), request))
    }

    @Test
    fun `a request that no variant answers falls back to the preferred variant`() {
        val request = VariantRequest.Resolved(setOf(VariantQualifier("staging")))
        assertEquals("demoDebug", chosen(flavored, request = request))
    }

    @Test
    fun `a project without a debug variant still has one`() {
        val benchmarks = listOf(variant("nonMinified", "nonMinified"), variant("benchmark", "benchmark"))
        assertEquals("benchmark", chosen(benchmarks))
        assertEquals("no variant", chosen(emptyList()))
    }

    @Test
    fun `an included build prefixes the path of its projects`() {
        assertEquals(":core:data", GradleIdentityPath.of(":", ":core:data").value)
        assertEquals(":", GradleIdentityPath.of(":", ":").value)
        assertEquals(":build-logic:convention", GradleIdentityPath.of(":build-logic", ":convention").value)
        assertEquals(":build-logic", GradleIdentityPath.of("build-logic", ":").value)
    }
}
