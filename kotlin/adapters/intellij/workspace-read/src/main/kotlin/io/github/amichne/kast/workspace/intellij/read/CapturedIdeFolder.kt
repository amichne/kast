package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.roots.SourceFolder
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.jps.model.java.JavaSourceRootProperties
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.kotlin.config.KotlinResourceRootType
import org.jetbrains.kotlin.config.KotlinSourceRootType

/** Whether an absent IDE root is proven to be generated code. Anything unproven keeps the ownership rejection. */
internal sealed interface AbsentRootContent {
    data object Unproven : AbsentRootContent

    data class GeneratedCode(val kind: WorkspaceSourceRootKind) : AbsentRootContent
}

internal sealed interface CapturedIdeFolder {
    /** The folder is retained only for the read action that captured it, to classify an undeclared absent root. */
    class Absent(val evidence: IdeSourceRootEvidence, val folder: SourceFolder) : CapturedIdeFolder

    data class Code(val root: IdeCodeSourceRoot) : CapturedIdeFolder

    data class Resource(val path: Path) : CapturedIdeFolder
}

/** Classifies one IDE source folder by its root type, and its code by kind and provenance. */
internal fun observeFolder(
    folder: SourceFolder,
    evidence: IdeSourceRootEvidence,
): Refinement<CapturedIdeFolder, NamedGradleSourceScopeFailure> {
    val type = folder.rootType
    when (type) {
        is JavaSourceRootType,
        is JavaResourceRootType,
        is KotlinSourceRootType,
        is KotlinResourceRootType -> Unit
        else -> return rejected(IdeRootMappingFailure.UnsupportedRootType(evidence))
    }
    // Gradle permits declared source directories that do not exist on disk. IDEA has no file
    // to classify or search in that case; retain the observation and admit the remaining roots.
    val file = folder.file ?: return Refinement.Refined(CapturedIdeFolder.Absent(evidence, folder))
    if (type is JavaResourceRootType || type is KotlinResourceRootType)
        return Refinement.Refined(CapturedIdeFolder.Resource(file.toNioPath()))
    val properties =
        folder.jpsElement.properties as? JavaSourceRootProperties
            ?: return rejected(IdeRootMappingFailure.SourcePropertiesUnavailable(evidence))
    return Refinement.Refined(
        CapturedIdeFolder.Code(
            IdeCodeSourceRoot(
                path = file.toNioPath(),
                kind = if (type.isForTests) WorkspaceSourceRootKind.TEST else WorkspaceSourceRootKind.PRODUCTION,
                provenance =
                    if (properties.isForGeneratedSources) WorkspaceSourceRootProvenance.GENERATED
                    else WorkspaceSourceRootProvenance.AUTHORED,
                evidence = evidence,
            )
        )
    )
}

// Read only for an undeclared absent root, so a declared one keeps needing no source properties.
internal fun absentContent(folder: SourceFolder): AbsentRootContent {
    val type = folder.rootType
    if (type is JavaResourceRootType || type is KotlinResourceRootType) return AbsentRootContent.Unproven
    val properties = folder.jpsElement.properties as? JavaSourceRootProperties ?: return AbsentRootContent.Unproven
    if (!properties.isForGeneratedSources) return AbsentRootContent.Unproven
    return AbsentRootContent.GeneratedCode(
        if (type.isForTests) WorkspaceSourceRootKind.TEST else WorkspaceSourceRootKind.PRODUCTION
    )
}

private fun rejected(cause: IdeRootMappingFailure) =
    Refinement.Rejected(NamedGradleSourceScopeFailure.RootMapping(cause))
