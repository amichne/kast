package io.github.amichne.kast.workspace.gradle.android

import com.android.builder.model.v2.ide.AbstractArtifact
import com.android.builder.model.v2.ide.ArtifactDependencies
import com.android.builder.model.v2.ide.BasicArtifact
import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.SourceProvider
import com.android.builder.model.v2.ide.SourceSetContainer
import com.android.builder.model.v2.ide.Variant
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.VariantDependencies

private const val UNIT_TEST_ARTIFACT = "_unit_test_"
private const val SCREENSHOT_TEST_ARTIFACT = "_screenshot_test_"
private const val ANDROID_TEST_ARTIFACT = "_android_test_"

/** What the plugin declares for one kind of component, by the kind. A kind that is not declared has no entry. */
private fun <T : Any> byKind(
    main: T?,
    fixtures: T?,
    hostTests: Map<String, T>,
    deviceTests: Map<String, T>,
): Map<AndroidComponentKind, T> =
    AndroidComponentKind.values()
        .mapNotNull { kind ->
            val declared =
                when (kind) {
                    AndroidComponentKind.MAIN -> main
                    AndroidComponentKind.TEST_FIXTURES -> fixtures
                    AndroidComponentKind.UNIT_TEST -> hostTests[UNIT_TEST_ARTIFACT]
                    AndroidComponentKind.SCREENSHOT_TEST -> hostTests[SCREENSHOT_TEST_ARTIFACT]
                    AndroidComponentKind.ANDROID_TEST -> deviceTests[ANDROID_TEST_ARTIFACT]
                }
            declared?.let { kind to it }
        }
        .toMap()

private fun <T : Any> named(name: String, value: T?): Map<String, T> =
    if (value == null) emptyMap() else mapOf(name to value)

@Suppress("DEPRECATION")
internal fun SourceSetContainer.providers(): Map<AndroidComponentKind, SourceProvider> =
    byKind(
        main = sourceProvider,
        fixtures = testFixturesSourceProvider,
        hostTests =
            sinceNewerPlugin({ hostTestSourceProviders }, { named(UNIT_TEST_ARTIFACT, unitTestSourceProvider) }),
        deviceTests =
            sinceNewerPlugin(
                { deviceTestSourceProviders },
                { named(ANDROID_TEST_ARTIFACT, androidTestSourceProvider) },
            ),
    )

@Suppress("DEPRECATION")
internal fun BasicVariant.artifacts(): Map<AndroidComponentKind, BasicArtifact> =
    byKind(
        main = mainArtifact,
        fixtures = testFixturesArtifact,
        hostTests = sinceNewerPlugin({ hostTestArtifacts }, { named(UNIT_TEST_ARTIFACT, unitTestArtifact) }),
        deviceTests = sinceNewerPlugin({ deviceTestArtifacts }, { named(ANDROID_TEST_ARTIFACT, androidTestArtifact) }),
    )

@Suppress("DEPRECATION")
internal fun Variant.artifacts(): Map<AndroidComponentKind, AbstractArtifact> =
    byKind(
        main = mainArtifact,
        fixtures = testFixturesArtifact,
        hostTests = sinceNewerPlugin({ hostTestArtifacts }, { named(UNIT_TEST_ARTIFACT, unitTestArtifact) }),
        deviceTests = sinceNewerPlugin({ deviceTestArtifacts }, { named(ANDROID_TEST_ARTIFACT, androidTestArtifact) }),
    )

@Suppress("DEPRECATION")
internal fun VariantDependencies.artifacts(): Map<AndroidComponentKind, ArtifactDependencies> =
    byKind(
        main = mainArtifact,
        fixtures = testFixturesArtifact,
        hostTests = sinceNewerPlugin({ hostTestArtifacts }, { named(UNIT_TEST_ARTIFACT, unitTestArtifact) }),
        deviceTests = sinceNewerPlugin({ deviceTestArtifacts }, { named(ANDROID_TEST_ARTIFACT, androidTestArtifact) }),
    )

internal fun BasicVariant.qualifiers(): Set<VariantQualifier> =
    (listOfNotNull(buildType) + productFlavors).map(::VariantQualifier).toSet()

internal fun AndroidDsl.defaults(): VariantDefaults =
    VariantDefaults(
        buildTypes = buildTypes.filter { it.isDefault == true }.map { VariantQualifier(it.name) }.toSet(),
        flavors = productFlavors.filter { it.isDefault == true }.map { VariantQualifier(it.name) }.toSet(),
    )

/** Every source set that the build declares by a name, before a variant selects from them. */
internal fun BasicAndroidProject.containers(): List<SourceSetContainer> =
    listOfNotNull(mainSourceSet) + buildTypeSourceSets + productFlavorSourceSets

/** The source sets that [variant] compiles: the main one, and those of its build type and flavors. */
internal fun BasicAndroidProject.containersOf(variant: BasicVariant): List<SourceSetContainer> {
    val qualifiers = variant.qualifiers()
    val qualified =
        (buildTypeSourceSets + productFlavorSourceSets).filter { container ->
            container.sourceProvider?.let { VariantQualifier(it.name) in qualifiers } == true
        }
    return listOfNotNull(mainSourceSet) + qualified
}

internal fun BasicArtifact.providers(): List<SourceProvider> =
    listOfNotNull(variantSourceProvider, multiFlavorSourceProvider)
