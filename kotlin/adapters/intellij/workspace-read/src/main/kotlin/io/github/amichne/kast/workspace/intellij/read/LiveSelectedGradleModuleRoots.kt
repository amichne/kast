package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.IExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.SourceFolder
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.net.URI
import java.nio.file.FileSystemNotFoundException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.jps.model.java.JavaSourceRootProperties
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.kotlin.config.KotlinResourceRootType
import org.jetbrains.kotlin.config.KotlinSourceRootType
import org.jetbrains.plugins.gradle.model.ExternalProject
import org.jetbrains.plugins.gradle.model.ExternalSourceSet
import org.jetbrains.plugins.gradle.model.data.AnnotationProcessingData
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData

internal data class CapturedSelectedGradleModuleRoots(
    val entries: List<WorkspaceSourceRootBoundary>,
    val ideRoots: List<IdeCodeSourceRoot>,
    val excludedRoots: Set<Path>,
    val unownedGeneratedRoots: List<UnownedGeneratedIdeRoot>,
    /** Roots of a source set whose module had no code folder at import. They stay outside [entries]. */
    val vacantRoots: List<WorkspaceSourceRootBoundary> = emptyList(),
)

/** Source observation is inaccessible until the module carries proof of selected-build ownership. */
internal class LiveSelectedGradleModuleRoots(
    private val admitted: AdmittedSelectedBuildModule,
    private val observation: IntellijReadObservation,
    private val limits: ReadLimits,
) {
    private val moduleName = BoundedModuleName.observe(admitted.identity.value, limits)
    private val entries = ArrayList<WorkspaceSourceRootBoundary>()
    private val ideRoots = ArrayList<IdeCodeSourceRoot>()
    private val excludedRoots = linkedSetOf<Path>()
    private val absentRoots = ArrayList<CapturedIdeFolder.Absent>()
    private val unownedGeneratedRoots = ArrayList<UnownedGeneratedIdeRoot>()
    private val declaredRoots = linkedSetOf<Path>()
    private var moduleRoots = 0

    fun capture(
        sourceSetsFor: (Module) -> Map<String, ExternalSourceSet>,
        sourceFolders: (Module) -> List<SourceFolder>,
        kotlinSourceSetNode: () -> DataNode<out ModuleData>?,
    ): Refinement<CapturedSelectedGradleModuleRoots, NamedGradleSourceScopeFailure> {
        when (val roots = captureIdeRoots(sourceFolders(admitted.module))) {
            is Refinement.Rejected -> return roots
            is Refinement.Refined -> Unit
        }
        val owner = admitted.owner.project
        val node = kotlinSourceSetNode()
        if (ideRoots.isEmpty() && absentRoots.isEmpty())
            return Refinement.Refined(vacantModule(owner, node, sourceSetsFor))
        val sourceSets =
            when (
                val captured =
                    CachedGradleSourceSets.capture(
                        admitted,
                        node,
                        { sourceSetsFor(admitted.module) },
                        observation,
                        limits,
                    )
            ) {
                is Refinement.Rejected -> return captured
                is Refinement.Refined -> captured.value
            }
        when (val captured = captureSourceSets(owner, sourceSets)) {
            is Refinement.Rejected -> return captured
            is Refinement.Refined -> Unit
        }
        when (val attributed = attributeAnnotationProcessorOutputs(owner, node, sourceSets.keys)) {
            is Refinement.Rejected -> return attributed
            is Refinement.Refined -> Unit
        }
        when (val checked = verifyAbsentRoots()) {
            is Refinement.Rejected -> return checked
            is Refinement.Refined -> Unit
        }
        return completed()
    }

    /**
     * IDEA gives a source set's module no code folder when none of its directories existed at import. The imported
     * model still owns those directories, so they are kept apart as vacant: source created there later is unimported,
     * not unowned. A project's own module has no source set and owns nothing. A source set the imported model does not
     * describe coherently never carried a root before, so it owns none here either and rejects nothing.
     */
    private fun vacantModule(
        owner: ExternalProject,
        node: DataNode<out ModuleData>?,
        sourceSetsFor: (Module) -> Map<String, ExternalSourceSet>,
    ): CapturedSelectedGradleModuleRoots {
        val occupied = completed().value
        if (node == null || node.key != GradleSourceSetData.KEY) return occupied
        val sourceSets =
            when (
                val captured =
                    CachedGradleSourceSets.capture(
                        admitted,
                        node,
                        { sourceSetsFor(admitted.module) },
                        observation,
                        limits,
                    )
            ) {
                is Refinement.Rejected -> return occupied
                is Refinement.Refined -> captured.value
            }
        return when (captureSourceSets(owner, sourceSets)) {
            is Refinement.Rejected -> occupied
            is Refinement.Refined -> occupied.copy(vacantRoots = entries.toList())
        }
    }

    // IDEA's Gradle import adds each source set's annotation-processor output as a generated root. It takes that
    // directory from the imported annotation-processing model, not from the source set's directories, so the source
    // set's own node supplies the ownership. Only this module's node counts, and only for a present IDE code root that
    // no source set declares; the scope then checks the root's kind and generated provenance against the IDE.
    private fun attributeAnnotationProcessorOutputs(
        owner: ExternalProject,
        node: DataNode<out ModuleData>?,
        sourceSetNames: Set<String>,
    ): Refinement<Unit, NamedGradleSourceScopeFailure> {
        if (node == null) return Refinement.Refined(Unit)
        val sourceSet = ownSourceSet(owner, node, sourceSetNames) ?: return Refinement.Refined(Unit)
        val present = ideRoots.mapTo(HashSet()) { it.path }
        val outputs =
            ExternalSystemApiUtil.getChildren(node, AnnotationProcessingData.KEY)
                .flatMap { ExternalSystemApiUtil.getChildren(it, AnnotationProcessingData.OUTPUT_KEY) }
                .mapNotNull { output -> outputRoot(output.data.outputPath)?.let { it to output.data.isTestSources } }
                .filter { (path, _) -> path in present && path !in declaredRoots }
                .distinctBy { (path, _) -> path }
        for ((path, test) in outputs) {
            ProgressManager.checkCanceled()
            val type = if (test) ExternalSystemSourceType.TEST_GENERATED else ExternalSystemSourceType.SOURCE_GENERATED
            when (val captured = captureRoot(owner, sourceSet, type, path)) {
                is Refinement.Rejected -> return captured
                is Refinement.Refined -> observation.count(IntellijReadCounter.SOURCE_ROOTS_ANNOTATION_PROCESSOR)
            }
        }
        return Refinement.Refined(Unit)
    }

    private fun ownSourceSet(owner: ExternalProject, node: DataNode<out ModuleData>, names: Set<String>): String? {
        val data = node.data as? GradleSourceSetData ?: return null
        val own =
            node.key == GradleSourceSetData.KEY &&
                data.id == ExternalSystemApiUtil.getExternalProjectId(admitted.module) &&
                data.linkedExternalProjectPath == owner.projectDir.path &&
                data.moduleName in names
        return if (own) data.moduleName else null
    }

    private fun outputRoot(raw: String): Path? =
        try {
            Path.of(raw).takeIf { it.isAbsolute && it.normalize() == it }
        } catch (_: InvalidPathException) {
            null
        }

    private fun verifyAbsentRoots(): Refinement<Unit, NamedGradleSourceScopeFailure> {
        for (absent in absentRoots) {
            val evidence = absent.evidence
            val path =
                when (val parsed = absentRootPath(evidence)) {
                    is Refinement.Rejected -> return parsed
                    is Refinement.Refined -> parsed.value
                }
            val verified =
                if (path in declaredRoots) verifyDeclaredAbsent(path, evidence) else excludeUndeclared(absent)
            if (verified is Refinement.Rejected) return verified
        }
        return Refinement.Refined(Unit)
    }

    private fun verifyDeclaredAbsent(
        path: Path,
        evidence: IdeSourceRootEvidence,
    ): Refinement<Unit, NamedGradleSourceScopeFailure> {
        val absent =
            try {
                Files.notExists(path)
            } catch (_: SecurityException) {
                false
            }
        if (!absent) return rejected(IdeRootMappingFailure.SourceFolderUnavailable(evidence))
        observation.count(IntellijReadCounter.SOURCE_ROOTS_ABSENT)
        return Refinement.Refined(Unit)
    }

    // The twin of NamedGradleSourceScope's ownership rule for roots IDEA has no file for. An undeclared absent root is
    // admitted only as a recorded generated exclusion; it has no files, so no owner can contain any of them.
    private fun excludeUndeclared(absent: CapturedIdeFolder.Absent): Refinement<Unit, NamedGradleSourceScopeFailure> =
        when (val content = translated(absent.evidence) { Refinement.Refined(absentContent(absent.folder)) }) {
            is Refinement.Rejected -> content
            is Refinement.Refined ->
                when (val classified = content.value) {
                    AbsentRootContent.Unproven -> rejected(IdeRootMappingFailure.GradleOwnerMissing(absent.evidence))
                    is AbsentRootContent.GeneratedCode -> {
                        unownedGeneratedRoots += UnownedGeneratedIdeRoot(absent.evidence, classified.kind)
                        Refinement.Refined(Unit)
                    }
                }
        }

    private fun absentRootPath(evidence: IdeSourceRootEvidence): Refinement<Path, NamedGradleSourceScopeFailure> =
        try {
            Refinement.Refined(Path.of(URI(evidence.root.value)))
        } catch (_: IllegalArgumentException) {
            rejected(IdeRootMappingFailure.SourceFolderUnavailable(evidence))
        } catch (_: FileSystemNotFoundException) {
            rejected(IdeRootMappingFailure.SourceFolderUnavailable(evidence))
        } catch (_: SecurityException) {
            rejected(IdeRootMappingFailure.SourceFolderUnavailable(evidence))
        }

    private fun completed() =
        Refinement.Refined(
            CapturedSelectedGradleModuleRoots(
                entries.toList(),
                ideRoots.toList(),
                excludedRoots.toSet(),
                unownedGeneratedRoots.toList(),
            )
        )

    private fun captureIdeRoots(folders: List<SourceFolder>): Refinement<Unit, NamedGradleSourceScopeFailure> {
        observation.count(IntellijReadCounter.SOURCE_ROOTS, amount = folders.size)
        if (folders.size > limits[ReadLimitParameter.MODEL_SOURCE_ROOTS_PER_MODULE].value) {
            observation.terminated(IntellijReadTermination.SOURCE_ROOT_ADMISSION_LIMIT)
            return Refinement.Rejected(NamedGradleSourceScopeFailure.CAPTURE_LIMIT)
        }
        for (folder in folders) {
            val evidence = IdeSourceRootEvidence(moduleName, BoundedSourceRootIdentity.observe(folder.url, limits))
            val captured =
                when (val result = captureFolder(folder, evidence)) {
                    is Refinement.Rejected -> return result
                    is Refinement.Refined -> result.value
                }
            when (captured) {
                is CapturedIdeFolder.Code -> ideRoots += captured.root
                is CapturedIdeFolder.Resource -> excludedRoots.add(captured.path)
                is CapturedIdeFolder.Absent -> absentRoots += captured
            }
        }
        return Refinement.Refined(Unit)
    }

    private fun captureSourceSets(
        owner: ExternalProject,
        sourceSets: Map<String, ExternalSourceSet>,
    ): Refinement<Unit, NamedGradleSourceScopeFailure> {
        if (sourceSets.isEmpty()) return Refinement.Rejected(NamedGradleSourceScopeFailure.MODEL_UNAVAILABLE)
        if (sourceSets.size > limits[ReadLimitParameter.MODEL_SOURCE_ROOTS_PER_MODULE].value)
            return Refinement.Rejected(NamedGradleSourceScopeFailure.CAPTURE_LIMIT)
        for ((name, sourceSet) in sourceSets) {
            ProgressManager.checkCanceled()
            if (name != sourceSet.name) return Refinement.Rejected(NamedGradleSourceScopeFailure.IDE_ROOT_INCOHERENT)
            when (val captured = captureSourceSet(owner, sourceSet)) {
                is Refinement.Rejected -> return captured
                is Refinement.Refined -> Unit
            }
        }
        return Refinement.Refined(Unit)
    }

    private fun captureSourceSet(
        owner: ExternalProject,
        sourceSet: ExternalSourceSet,
    ): Refinement<Unit, NamedGradleSourceScopeFailure> {
        for ((type, directories) in sourceSet.sources) {
            for (path in directories.srcDirs) {
                when (
                    val captured =
                        captureRoot(owner = owner, sourceSet = sourceSet.name, type = type, path = path.toPath())
                ) {
                    is Refinement.Rejected -> return captured
                    is Refinement.Refined -> Unit
                }
            }
        }
        return Refinement.Refined(Unit)
    }

    private fun captureRoot(
        owner: ExternalProject,
        sourceSet: String,
        type: IExternalSystemSourceType,
        path: Path,
    ): Refinement<Unit, NamedGradleSourceScopeFailure> {
        if (++moduleRoots > limits[ReadLimitParameter.MODEL_SOURCE_ROOTS_PER_MODULE].value)
            return Refinement.Rejected(NamedGradleSourceScopeFailure.CAPTURE_LIMIT)
        declaredRoots.add(path)
        if (type.isResource || type.isExcluded) excludedRoots.add(path)
        if (!type.isResource)
            entries +=
                WorkspaceSourceRootBoundary(
                    ideaModuleName = admitted.identity.value,
                    linkedBuildRoot = admitted.ownership.build.path,
                    gradleProjectPath = owner.path,
                    sourceSetName = sourceSet,
                    sourceRoot = path,
                    sourceKind = if (type.isTest) WorkspaceSourceRootKind.TEST else WorkspaceSourceRootKind.PRODUCTION,
                    provenance =
                        if (type.isGenerated) WorkspaceSourceRootProvenance.GENERATED
                        else WorkspaceSourceRootProvenance.AUTHORED,
                )
        return Refinement.Refined(Unit)
    }

    // Platform root getters may throw unchecked failures. Translate them here while identity is still available;
    // cancellation is control flow and must leave this boundary unchanged.
    private fun captureFolder(
        folder: SourceFolder,
        evidence: IdeSourceRootEvidence,
    ): Refinement<CapturedIdeFolder, NamedGradleSourceScopeFailure> =
        translated(evidence) { observeFolder(folder, evidence) }

    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> translated(
        evidence: IdeSourceRootEvidence,
        observe: () -> Refinement<T, NamedGradleSourceScopeFailure>,
    ): Refinement<T, NamedGradleSourceScopeFailure> =
        try {
            observe()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            observation.unexpected(
                IntellijReadUnexpectedFailure.capture(IntellijReadStage.MODEL_CAPTURE, failure, limits)
            )
            rejected(IdeRootMappingFailure.SourceFolderObservationFailed(evidence))
        }

    private fun observeFolder(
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
    private fun absentContent(folder: SourceFolder): AbsentRootContent {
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
}

/** Whether an absent IDE root is proven to be generated code. Anything unproven keeps the ownership rejection. */
private sealed interface AbsentRootContent {
    data object Unproven : AbsentRootContent

    data class GeneratedCode(val kind: WorkspaceSourceRootKind) : AbsentRootContent
}

private sealed interface CapturedIdeFolder {
    /** The folder is retained only for the read action that captured it, to classify an undeclared absent root. */
    class Absent(val evidence: IdeSourceRootEvidence, val folder: SourceFolder) : CapturedIdeFolder

    data class Code(val root: IdeCodeSourceRoot) : CapturedIdeFolder

    data class Resource(val path: Path) : CapturedIdeFolder
}
