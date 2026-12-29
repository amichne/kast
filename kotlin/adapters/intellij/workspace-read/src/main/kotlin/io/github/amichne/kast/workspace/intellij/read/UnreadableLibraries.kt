package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.LibraryOrSdkOrderEntry
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.OrderEntry
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.util.concurrency.annotations.RequiresReadLock
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.UnreadableLibrary
import io.github.amichne.kast.workspace.contract.WorkspaceModuleIdentity
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Properties
import org.jetbrains.kotlin.metadata.deserialization.MetadataVersion
import org.jetbrains.kotlin.metadata.jvm.deserialization.ModuleMapping

/** Android's `R` classes. They hold resource numbers and no function, and a normal build does not make each of them. */
private val ANDROID_RESOURCE_CLASSES = Regex("""/intermediates/\w*r_class_jar/.*/R\.jar!/$""")

/**
 * The libraries and the JDK that a module compiles against and that the IDE cannot read:
 * - one without a file, because the import did not find it;
 * - an archive or a class directory that is missing or has no content;
 * - a Kotlin library whose metadata is newer than the IDE knows.
 *
 * A call of such a library does not resolve, or it resolves to another function that the IDE sees. So no search of this
 * module can prove that a library function has no call there. The same applies to each module that depends on it,
 * because the IDE infers the type of a declaration from its source, and that type can come from such a library.
 *
 * Three cases are not found here: a damaged class file in an archive that opens, an archive of a newer Kotlin version
 * from which a tool removed the `.kotlin_module` file, and a library that the build model does not name at all.
 */
object UnreadableLibraries {
    /** The libraries that the IDE cannot read of [modules] and of each module that they depend on. */
    @RequiresReadLock
    fun of(project: Project, modules: Set<WorkspaceModuleIdentity>): List<UnreadableLibrary> {
        val manager = ModuleManager.getInstance(project)
        val readable = hashMapOf<String, Boolean>()
        return withDependencies(modules.mapNotNull { manager.findModuleByName(it.value) })
            .sortedBy(Module::getName)
            .flatMap { module ->
                module
                    .compiledAgainst()
                    .flatMap { entry -> entry.unreadable { url -> readable.getOrPut(url) { isReadable(url) } } }
                    .distinct()
                    .sorted()
                    .mapNotNull { library -> unreadable(module, library) }
            }
    }

    private fun withDependencies(modules: List<Module>): Set<Module> {
        val pending = ArrayDeque(modules)
        val found = linkedSetOf<Module>()
        while (pending.isNotEmpty()) {
            val module = pending.removeFirst()
            if (found.add(module)) pending += module.compiledAgainst().mapNotNull { (it as? ModuleOrderEntry)?.module }
        }
        return found
    }

    private fun Module.compiledAgainst(): List<OrderEntry> {
        val entries = mutableListOf<OrderEntry>()
        OrderEnumerator.orderEntries(this).compileOnly().forEach(entries::add)
        return entries
    }

    private fun OrderEntry.unreadable(isReadable: (String) -> Boolean): List<String> =
        if (!isValid || isWithoutFile()) listOf((this as? JdkOrderEntry)?.jdkName ?: presentableName)
        else
            classRoots()
                .filterNot { it.contains(ANDROID_RESOURCE_CLASSES) || isReadable(it) }
                .map {
                    it.removeSuffix(JarFileSystem.JAR_SEPARATOR).substringAfterLast('/')
                }

    /** The Gradle import keeps a library that it does not find without a root. A Kotlin SDK has no root by design. */
    private fun OrderEntry.isWithoutFile(): Boolean = this is LibraryOrderEntry && classRoots().isEmpty()

    private fun OrderEntry.classRoots(): List<String> =
        (this as? LibraryOrSdkOrderEntry)?.getRootUrls(OrderRootType.CLASSES).orEmpty().toList()

    private fun isReadable(url: String): Boolean {
        val root = VirtualFileManager.getInstance().findFileByUrl(url)
        return root != null &&
            root.children.isNotEmpty() &&
            root.kotlinModules().all { it.hasKnownVersion(::moduleVersion) } &&
            root.findFileByRelativePath("default/manifest")?.hasKnownVersion(::klibVersion) != false
    }

    private fun VirtualFile.kotlinModules(): List<VirtualFile> =
        findChild("META-INF")?.children.orEmpty().filter { it.name.endsWith(".${ModuleMapping.MAPPING_FILE_EXT}") }

    private fun moduleVersion(content: InputStream): IntArray? =
        ModuleMapping.readVersionNumber(DataInputStream(content))

    private fun klibVersion(content: InputStream): IntArray? {
        val parts = Properties().apply { load(content) }.getProperty("metadata_version").orEmpty().split('.')
        val numbers = parts.mapNotNull(String::toIntOrNull)
        return if (numbers.size == parts.size) numbers.toIntArray() else null
    }

    /** A file without a version is no proof of a library that the IDE cannot read. */
    private fun VirtualFile.hasKnownVersion(read: (InputStream) -> IntArray?): Boolean {
        val version =
            try {
                inputStream.use(read)
            } catch (_: IOException) {
                null
            }
        return version == null ||
            MetadataVersion(version, isStrictSemantics = false).isCompatibleWithCurrentCompilerVersion()
    }

    private fun unreadable(module: Module, library: String): UnreadableLibrary? =
        when (val parsed = UnreadableLibrary.parse(module.name, library)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> null
        }
}
