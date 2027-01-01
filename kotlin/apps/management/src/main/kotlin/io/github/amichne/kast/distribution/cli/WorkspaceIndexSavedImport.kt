package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibraryFile
import io.github.amichne.kast.distribution.contract.gradle.ImportedLibraryFileAdmission
import io.github.amichne.kast.distribution.contract.gradle.PrivateModelContent
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Who receives a saved model. */
internal enum class ModelUse {
    /** Another workspace of this machine, which keeps the record of the import as it is. */
    THIS_MACHINE,

    /** An archive. Its checkout can be of any revision, so the Host that opens the model compares the record first. */
    ARCHIVE,
}

@Serializable private data class ProjectProperties(val keyToString: SavedGradleImport)

private val ideaProperties = Json { ignoreUnknownKeys = true }

/** Retain only what the Host saved about its import. IDEA also saves arbitrary plugin preferences in this component. */
internal fun importProperty(properties: String, use: ModelUse): String? =
    try {
        val saved = ideaProperties.decodeFromString<ProjectProperties>(properties).keyToString
        val kept =
            when (use) {
                ModelUse.THIS_MACHINE -> saved
                ModelUse.ARCHIVE -> saved.copy(checkout = null, archived = saved.archived ?: saved.checkout)
            }
        containerJson.encodeToString(ProjectProperties(kept))
    } catch (_: SerializationException) {
        null
    }

/** Which checkout a saved model was imported from, or null when nothing recorded it. */
internal fun importedCheckoutOf(properties: String): CheckoutEvidence? =
    try {
        val saved = ideaProperties.decodeFromString<ProjectProperties>(properties).keyToString
        (saved.archived ?: saved.checkout)?.let { ideaProperties.decodeFromString<CheckoutEvidence>(it) }
    } catch (_: SerializationException) {
        CheckoutEvidence.Unknown
    }

/** The libraries that an import wrote into its checkout. The Host keeps a copy of each below [directory]. */
internal class KeptLibraries(private val directory: String) {
    fun accepts(name: String): Boolean =
        name.startsWith(directory) &&
            ImportedLibraryFile.parse(name.removePrefix(directory)) is ImportedLibraryFileAdmission.Admitted

    fun names(checkout: CheckoutEvidence?): List<String> =
        when (checkout) {
            null,
            CheckoutEvidence.Unknown -> emptyList()
            is CheckoutEvidence.Known -> checkout.imported.libraries.map { directory + it.file.name }
        }
}

/** What an index archive holds besides its index. */
internal sealed interface IndexModel {
    data object Absent : IndexModel

    sealed interface Present : IndexModel {
        data object Portable : Present

        data class Unfit(val defect: IndexModelDefect) : Present
    }
}

/** Why a baseline cannot have the index of an archive. */
internal enum class IndexModelDefect(val advice: String) {
    HOLDS_A_GRADLE_MODEL("the policy does not ask for one"),
    HOLDS_NO_GRADLE_MODEL(
        "the policy asks for one, but the Host has no complete model of the build, or a JAR of it is absent"
    ),
    REPOSITORY_ADDRESS_WITH_CREDENTIAL(
        "a repository URL of the build has a user name, a password or a query. Move it into a credentials block, or " +
            "set \"gradleModel\" to false"
    ),
    IDE_RUN_CONFIGURATIONS(
        "a plugin of the build, such as idea-ext, gives run configurations to the IDE, and their environment can " +
            "hold a secret. Set \"gradleModel\" to false"
    ),
    IMPORTED_CHECKOUT_UNKNOWN(
        "nothing shows which files the import read. A file changed during the import, a link or an included build " +
            "leads out of the checkout, or the checkout is too large. The IDE log of the workspace names the cause " +
            "after kast_managed_import_checkout. Remove it, then produce from a new clone"
    ),
}

internal fun WorkspaceIndexManifest.indexModel(): IndexModel =
    if (project == null) IndexModel.Absent
    else
        when (model) {
            null,
            ArchivedModel.CHECKOUT_UNKNOWN -> IndexModel.Present.Unfit(IndexModelDefect.IMPORTED_CHECKOUT_UNKNOWN)
            ArchivedModel.HOLDS_REPOSITORY_CREDENTIALS ->
                IndexModel.Present.Unfit(IndexModelDefect.REPOSITORY_ADDRESS_WITH_CREDENTIAL)
            ArchivedModel.HOLDS_RUN_CONFIGURATIONS -> IndexModel.Present.Unfit(IndexModelDefect.IDE_RUN_CONFIGURATIONS)
            ArchivedModel.PORTABLE -> IndexModel.Present.Portable
        }

/** A baseline holds the model that its policy asks for, and no other one. */
internal fun publishedModel(model: IndexModel, asked: Boolean): Refinement<Unit, IndexModelDefect> =
    when (model) {
        IndexModel.Absent ->
            if (asked) Refinement.Rejected(IndexModelDefect.HOLDS_NO_GRADLE_MODEL) else Refinement.Refined(Unit)
        is IndexModel.Present ->
            when {
                !asked -> Refinement.Rejected(IndexModelDefect.HOLDS_A_GRADLE_MODEL)
                else ->
                    when (model) {
                        IndexModel.Present.Portable -> Refinement.Refined(Unit)
                        is IndexModel.Present.Unfit -> Refinement.Rejected(model.defect)
                    }
            }
    }

/** Whether the Gradle model in an archive can serve another machine. */
@Serializable
internal enum class ArchivedModel {
    PORTABLE,

    /** The address of a repository has a user name, a password or a query, which can be a secret. */
    HOLDS_REPOSITORY_CREDENTIALS,

    /** The build gave the IDE run configurations, whose environment can hold a secret. */
    HOLDS_RUN_CONFIGURATIONS,

    /** The Host did not record what the import read. A Host that opens this model imports the build again. */
    CHECKOUT_UNKNOWN,
}

internal fun CheckoutEvidence.archivedModel(): ArchivedModel =
    when (this) {
        CheckoutEvidence.Unknown -> ArchivedModel.CHECKOUT_UNKNOWN
        is CheckoutEvidence.Known ->
            when (imported.privateContent) {
                PrivateModelContent.REPOSITORY_CREDENTIALS -> ArchivedModel.HOLDS_REPOSITORY_CREDENTIALS
                PrivateModelContent.RUN_CONFIGURATIONS -> ArchivedModel.HOLDS_RUN_CONFIGURATIONS
                PrivateModelContent.NONE -> ArchivedModel.PORTABLE
            }
    }
