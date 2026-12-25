package io.github.amichne.kast.workspace.intellij.read

/** One bounded line for a person. The module and the root keep the bounds that their capture gave them. */
fun NamedGradleSourceScopeFailure.explanation(): String =
    when (this) {
        NamedGradleSourceScopeFailure.MODEL_UNAVAILABLE -> "IntelliJ has no Gradle model for this workspace"
        NamedGradleSourceScopeFailure.IDE_ROOT_INCOHERENT -> "a source folder of IntelliJ is not coherent"
        NamedGradleSourceScopeFailure.OWNER_UNAVAILABLE -> "a source folder has no Gradle project"
        NamedGradleSourceScopeFailure.CAPTURE_LIMIT -> "the Gradle model is larger than a read limit of Kast"
        NamedGradleSourceScopeFailure.PROJECT_UNAVAILABLE -> "the IntelliJ project is not open"
        NamedGradleSourceScopeFailure.INDEXING -> "IntelliJ builds its indexes"
        is NamedGradleSourceScopeFailure.ModelRejected ->
            "the source folders of the Gradle model are not coherent: " +
                cause.failures.joinToString { it::class.simpleName.orEmpty() }
        is NamedGradleSourceScopeFailure.ObservationFailed -> "the read of the Gradle model failed at ${stage.name}"
        is NamedGradleSourceScopeFailure.ModuleOwnership ->
            "module ${module.value} has no readable project in the Gradle model: ${cause.name}"
        is NamedGradleSourceScopeFailure.RootMapping ->
            "module ${cause.evidence.module.value} has a source folder that does not agree with the Gradle model: " +
                "${cause.evidence.root.value}, ${cause.reason()}"
    }

private fun IdeRootMappingFailure.reason(): String =
    when (this) {
        is IdeRootMappingFailure.SourceFolderUnavailable -> "the folder is not available"
        is IdeRootMappingFailure.SourceFolderObservationFailed -> "the folder cannot be read"
        is IdeRootMappingFailure.GradleOwnerMissing -> "no source set declares it"
        is IdeRootMappingFailure.UnsupportedRootType -> "its type is not supported"
        is IdeRootMappingFailure.SourcePropertiesUnavailable -> "its properties are not available"
        is IdeRootMappingFailure.RootClassificationMismatch -> "IntelliJ and Gradle give it different types"
    }
