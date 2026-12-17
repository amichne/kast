package io.github.amichne.kast.runtime.hosted.lifecycle

import com.amazon.ion.IonException
import com.amazon.ion.IonReader
import com.amazon.ion.IonType
import com.amazon.ion.IonWriter
import com.amazon.ion.system.IonBinaryWriterBuilder
import com.amazon.ion.system.IonReaderBuilder
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.remote.ExternalSystemProgressNotificationManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.JDOMUtil
import io.github.amichne.kast.distribution.contract.gradle.GradleModelRelocationRecord
import io.github.amichne.kast.runtime.hosted.isWithin
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import net.jpountz.lz4.LZ4FrameInputStream
import org.jdom.JDOMException

/** Why a seeded sibling model did not move to this workspace. The Host then imports as it does for a new workspace. */
internal enum class GradleModelRelocationFailure {
    /** The record is unreadable, has another schema, names another root, or names a file outside the model. */
    INVALID_RECORD,

    /** A listed file is absent or is not a regular file of its own. */
    MISSING_FILE,

    /** The saved model or a project file could not be read or rewritten. */
    UNREADABLE_MODEL,

    /** The donor's tracker saved no clean Gradle input checksums for its root. */
    NO_TRACKED_INPUTS,

    /** A Gradle input that the donor's model read lies under the root but is absent here: another project. */
    INPUTS_ABSENT,
}

/** The Gradle input checksums that a moved model was imported from, keyed by their paths under the new root. */
@JvmInline internal value class RelocatedGradleInputs(val checksums: Map<String, Long>)

internal sealed interface GradleModelRelocation {
    /** No sibling model was seeded. */
    data object Absent : GradleModelRelocation

    /** The seeded files were deleted, so the project opens without an imported model. */
    data class Rejected(val failure: GradleModelRelocationFailure) : GradleModelRelocation

    /** Every seeded file now names this root. */
    data class Relocated(val inputs: RelocatedGradleInputs) : GradleModelRelocation
}

/**
 * Moves a seeded sibling model to the managed Host's root before the project opens, and keeps the moved model's input
 * checksums for the reuse check. IntelliJ reads the external model and the module files when the project opens.
 */
internal suspend fun relocateSeededGradleModelBeforeOpen(root: CanonicalWorkspaceRoot) {
    val host = ManagedHeadlessHost.current() ?: return
    val relocation = withContext(Dispatchers.IO) { relocateSeededGradleModel(host.environment.system, root) }
    RelocatedGradleModels.record(root, relocation)
}

/**
 * Moves a seeded sibling model to [root]. IntelliJ then loads the model's modules from the moved project files. Every
 * outcome consumes the record. A rejection also deletes the seeded files, so a partial model never opens.
 */
internal fun relocateSeededGradleModel(system: Path, root: CanonicalWorkspaceRoot): GradleModelRelocation {
    val storage = GradleModelRelocationFiles(system)
    val recorded = storage.record() ?: return GradleModelRelocation.Absent
    val record = parseRelocationRecord(recorded)
    val outcome =
        when (val files = record?.let { admittedFiles(storage, it, root) }) {
            null -> GradleModelRelocation.Rejected(GradleModelRelocationFailure.INVALID_RECORD)
            else -> relocate(storage, files, GradleRootRelocation(record.from, root.value), root)
        }
    if (outcome is GradleModelRelocation.Rejected && record != null) storage.discard(record.files)
    storage.consumeRecord()
    Logger.getInstance(GradleModelRelocation::class.java).info("kast_gradle_model_relocation ${outcome.observation()}")
    return outcome
}

private fun GradleModelRelocation.observation(): String =
    when (this) {
        GradleModelRelocation.Absent -> "outcome=ABSENT"
        is GradleModelRelocation.Rejected -> "outcome=REJECTED failure=$failure"
        is GradleModelRelocation.Relocated -> "outcome=RELOCATED inputs=${inputs.checksums.size}"
    }

private val relocationJson = Json { ignoreUnknownKeys = true }

private const val PROJECT_DATA = "external_build_system/project.dat"
private const val TRACKER_STATE = "cache-state.xml"
private const val LZ4_MAGIC = 0x184D2204

private fun parseRelocationRecord(text: String): GradleModelRelocationRecord? =
    try {
        relocationJson.decodeFromString(GradleModelRelocationRecord.serializer(), text).takeIf {
            it.schemaVersion == GradleModelRelocationRecord.SCHEMA_VERSION
        }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

/** The listed files, resolved under the system directory, when the record names this root and only project files. */
private fun admittedFiles(
    storage: GradleModelRelocationFiles,
    record: GradleModelRelocationRecord,
    root: CanonicalWorkspaceRoot,
): List<Path>? {
    val roots = record.to == root.value && record.from != root.value && storage.absoluteNormalized(record.from)
    if (!roots || record.files.isEmpty() || record.files.toSet().size != record.files.size) return null
    return record.files.map { name ->
        val projectFile = name.endsWith(".xml") || name.endsWith("/$PROJECT_DATA")
        storage.projectFile(name)?.takeIf { projectFile } ?: return null
    }
}

private fun relocate(
    storage: GradleModelRelocationFiles,
    files: List<Path>,
    relocation: GradleRootRelocation,
    root: CanonicalWorkspaceRoot,
): GradleModelRelocation {
    val tracker = files.singleOrNull { it.fileName.toString() == TRACKER_STATE }
    if (tracker == null || files.none { it.endsWith(PROJECT_DATA) })
        return GradleModelRelocation.Rejected(GradleModelRelocationFailure.INVALID_RECORD)
    if (!files.all(storage::regular)) return GradleModelRelocation.Rejected(GradleModelRelocationFailure.MISSING_FILE)
    val moved = moveFiles(storage, files, relocation)
    if (moved != null) return GradleModelRelocation.Rejected(moved)
    val inputs =
        storage.read(tracker)?.let { trackedInputs(it.decodeToString(), root) }
            ?: return GradleModelRelocation.Rejected(GradleModelRelocationFailure.NO_TRACKED_INPUTS)
    val absent = inputs.checksums.keys.any { it.isWithin(root) && !storage.regularInput(it) }
    return if (absent) GradleModelRelocation.Rejected(GradleModelRelocationFailure.INPUTS_ABSENT)
    else GradleModelRelocation.Relocated(inputs)
}

/** Rewrites every file in place; the failure that stopped it, or null. */
private fun moveFiles(
    storage: GradleModelRelocationFiles,
    files: List<Path>,
    relocation: GradleRootRelocation,
): GradleModelRelocationFailure? {
    for (file in files) {
        val bytes = storage.read(file) ?: return GradleModelRelocationFailure.UNREADABLE_MODEL
        val moved =
            if (!file.endsWith(PROJECT_DATA)) relocation.text(bytes.decodeToString()).toByteArray()
            else relocatedModel(bytes, relocation) ?: return GradleModelRelocationFailure.UNREADABLE_MODEL
        if (!storage.replace(file, moved)) return GradleModelRelocationFailure.UNREADABLE_MODEL
    }
    return null
}

/**
 * IntelliJ stores the external model as Ion, optionally in an LZ4 frame, and reads either form. Paths appear as
 * strings, symbols, and struct field names; each one under the donor root moves. Everything else is copied value by
 * value.
 */
private fun relocatedModel(bytes: ByteArray, relocation: GradleRootRelocation): ByteArray? {
    val compressed = bytes.size >= 4 && ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == LZ4_MAGIC
    return try {
        val input: InputStream =
            if (compressed) LZ4FrameInputStream(ByteArrayInputStream(bytes)) else ByteArrayInputStream(bytes)
        input.use { relocatedIon(it, relocation, bytes.size * 2) }
    } catch (_: IOException) {
        null
    } catch (_: IonException) {
        null
    }
}

private fun relocatedIon(input: InputStream, relocation: GradleRootRelocation, capacity: Int): ByteArray {
    val output = ByteArrayOutputStream(capacity)
    IonReaderBuilder.standard().build(input).use { reader ->
        IonBinaryWriterBuilder.standard().build(output).use { writer -> reader.copyTo(writer, relocation) }
    }
    return output.toByteArray()
}

private fun IonReader.copyTo(writer: IonWriter, relocation: GradleRootRelocation) {
    while (true) {
        val type = next() ?: return
        if (isInStruct) writer.setFieldName(relocation.text(fieldName))
        writer.setTypeAnnotations(*typeAnnotations)
        if (isNullValue) {
            writer.writeNull(type)
            continue
        }
        when (type) {
            IonType.STRING -> writer.writeString(relocation.text(stringValue()))
            IonType.SYMBOL -> writer.writeSymbol(relocation.text(stringValue()))
            IonType.BOOL -> writer.writeBool(booleanValue())
            IonType.INT -> writer.writeInt(bigIntegerValue())
            IonType.FLOAT -> writer.writeFloat(doubleValue())
            IonType.DECIMAL -> writer.writeDecimal(decimalValue())
            IonType.TIMESTAMP -> writer.writeTimestamp(timestampValue())
            IonType.CLOB -> writer.writeClob(newBytes())
            IonType.BLOB -> writer.writeBlob(newBytes())
            IonType.NULL -> writer.writeNull()
            IonType.LIST,
            IonType.SEXP,
            IonType.STRUCT -> {
                stepIn()
                writer.stepIn(type)
                copyTo(writer, relocation)
                stepOut()
                writer.stepOut()
            }
            IonType.DATAGRAM -> error("A reader never positions on a datagram")
        }
    }
}

/** Replaces the donor root wherever it begins a path; a sibling directory that only shares its prefix stays. */
internal class GradleRootRelocation(private val from: String, private val to: String) {
    private val pattern = Regex(Regex.escape(from) + """(?=[/\\;:"'\s<>&!]|$)""")
    private val replacement = Regex.escapeReplacement(to)

    fun text(value: String): String = if (from !in value) value else pattern.replace(value, replacement)
}

@Serializable private data class TrackerState(val projectData: Map<String, Map<String, TrackedProject>> = emptyMap())

@Serializable
private data class TrackedProject(val isDirty: Boolean = false, val settingsTracker: TrackedSettings? = null)

@Serializable
private data class TrackedSettings(val isDirty: Boolean = false, val settingsFiles: Map<String, Long> = emptyMap())

/** The donor's last synchronized Gradle inputs, as its tracker saved them; null unless clean and complete. */
private fun trackedInputs(text: String, root: CanonicalWorkspaceRoot): RelocatedGradleInputs? {
    val component =
        try {
            JDOMUtil.load(text).getChildren("component").singleOrNull {
                it.getAttributeValue("name") == "ExternalSystemProjectTracker"
            }
        } catch (_: JDOMException) {
            null
        } catch (_: IOException) {
            null
        } ?: return null
    val state =
        try {
            relocationJson.decodeFromString(TrackerState.serializer(), component.text)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
    val project = state.projectData[IntellijWorkspaceRefreshPort.GRADLE.id]?.get(root.value) ?: return null
    val settings = project.settingsTracker ?: return null
    if (project.isDirty || settings.isDirty || settings.settingsFiles.isEmpty()) return null
    return RelocatedGradleInputs(settings.settingsFiles)
}

/**
 * The only file effects of a relocation: the record and the files it names in the Host's private system directory, and
 * whether a Gradle input the donor read exists under the new root. Every expected I/O failure becomes an absent value.
 */
internal class GradleModelRelocationFiles(private val system: Path) {
    private val recordPath = GradleModelRelocationRecord.path(system)

    fun record(): String? =
        if (Files.notExists(recordPath, NOFOLLOW_LINKS)) null
        else read(recordPath, MAXIMUM_RECORD_BYTES)?.decodeToString() ?: ""

    fun consumeRecord() = delete(recordPath)

    /** A relative, normalized name of a file inside the system directory, or null. */
    fun projectFile(name: String): Path? =
        try {
            val file = system.resolve(name)
            file.takeIf { !system.fileSystem.getPath(name).isAbsolute && it.normalize() == it && it.startsWith(system) }
        } catch (_: InvalidPathException) {
            null
        }

    fun absoluteNormalized(raw: String): Boolean =
        try {
            system.fileSystem.getPath(raw).let { it.isAbsolute && it.normalize() == it && it.toString() == raw }
        } catch (_: InvalidPathException) {
            false
        }

    fun regular(file: Path): Boolean = Files.isRegularFile(file, NOFOLLOW_LINKS)

    fun regularInput(path: String): Boolean =
        try {
            Files.isRegularFile(system.fileSystem.getPath(path), NOFOLLOW_LINKS)
        } catch (_: InvalidPathException) {
            false
        }

    fun read(file: Path, limit: Long = MAXIMUM_PROJECT_FILE_BYTES): ByteArray? =
        try {
            if (Files.size(file) > limit) null else Files.readAllBytes(file)
        } catch (_: IOException) {
            null
        }

    /** Replaces [file] atomically, so IntelliJ never reads a half-written model. */
    fun replace(file: Path, bytes: ByteArray): Boolean =
        try {
            val staged = file.resolveSibling(".${file.fileName}.relocating")
            Files.write(staged, bytes)
            Files.move(staged, file, REPLACE_EXISTING, ATOMIC_MOVE)
            true
        } catch (_: IOException) {
            false
        }

    /** Deletes the listed files that lie inside the system directory. */
    fun discard(names: List<String>) {
        names.mapNotNull(::projectFile).forEach(::delete)
    }

    private fun delete(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (_: IOException) {
            Logger.getInstance(GradleModelRelocation::class.java).warn("kast_gradle_model_relocation cleanup=FAILED")
        }
    }

    private companion object {
        const val MAXIMUM_RECORD_BYTES = 1_048_576L
        const val MAXIMUM_PROJECT_FILE_BYTES = 268_435_456L
    }
}

/**
 * The inputs of a moved model, for this Host's lifetime. IntelliJ drops the saved tracker state when the workspace
 * model was not loaded from its cache, which is always so after a move. Reuse then compares the live Gradle inputs with
 * these checksums instead. An owned import replaces the moved model, so it also ends this evidence.
 */
internal object RelocatedGradleModels {
    private class Moved(val inputs: RelocatedGradleInputs) {
        val synchronized = AtomicBoolean(false)
    }

    private val moved = ConcurrentHashMap<String, Moved>()

    fun record(root: CanonicalWorkspaceRoot, relocation: GradleModelRelocation) {
        when (relocation) {
            GradleModelRelocation.Absent,
            is GradleModelRelocation.Rejected -> moved.remove(root.value)
            is GradleModelRelocation.Relocated -> moved[root.value] = Moved(relocation.inputs)
        }
    }

    fun inputs(root: CanonicalWorkspaceRoot): RelocatedGradleInputs? = moved[root.value]?.inputs

    fun replaced(root: CanonicalWorkspaceRoot) {
        moved.remove(root.value)
    }

    /**
     * Tells IntelliJ's project tracker that the moved model is synchronized, once. The tracker marks a project dirty
     * when its workspace model cache is absent, and only a finished resolve task clears that mark. The comparison has
     * proved that the inputs match the donor's last successful import, which is what a finished resolve would record.
     * Kast's own import observers ignore the notification: no resolve task with this id exists.
     */
    fun announceSynchronized(project: Project, root: CanonicalWorkspaceRoot) {
        val entry = moved[root.value] ?: return
        if (!entry.synchronized.compareAndSet(false, true)) return
        val id =
            ExternalSystemTaskId.create(
                IntellijWorkspaceRefreshPort.GRADLE,
                ExternalSystemTaskType.RESOLVE_PROJECT,
                project,
            )
        val notifications = ExternalSystemProgressNotificationManagerImpl.getInstanceImpl()
        notifications.onStart(root.value, id)
        notifications.onSuccess(root.value, id)
        notifications.onEnd(root.value, id)
        Logger.getInstance(GradleModelRelocation::class.java).info("kast_gradle_model_relocation tracker=SYNCHRONIZED")
    }
}
