package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlinx.serialization.Serializable
import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Integrity of the optional project files, independent of the Host's decision about model freshness. */
@Serializable internal data class IndexProject(val root: String, val sha256: String)

/** The SHA-256 of the sorted Gradle cache JAR paths that a complete model's libraries use. */
@Serializable @JvmInline internal value class LibraryRoots(val sha256: String)

private const val USER_HOME_JAR = "jar://\$USER_HOME$/"

/**
 * IntelliJ's ProjectUtil keys the external model by the presentable URL. ManagedHeadlessProjectStore keys .idea by the
 * first half of the workspace digest. Unknown layouts simply have no exportable project.
 */
internal class IndexProjectLayout(private val root: Path) {
    private val idea = "kast-projects/${ContainerId.forWorkspace(root).text.take(32)}/.idea"
    private val name = root.fileName.toString().lowercase().removeSuffix(".ipr")
    private val cache = "projects/$name.${Integer.toHexString(root.toString().hashCode())}"
    private val external = "$cache/external_build_system"
    private val modules = "$external/project/modules.xml"
    private val libraries = "$external/project/libraries.xml"
    private val modulePrefix = "$external/modules/"
    private val workspace = "$idea/workspace.xml"
    private val tracker = "$cache/cache-state.xml"
    private val gradle = "$idea/gradle.xml"
    private val misc = "$idea/misc.xml"
    private val modelCache = "$cache/project-model-cache/cache.data"
    private val required =
        setOf(
            workspace,
            tracker,
            gradle,
            misc,
            modules,
            "$external/project.dat",
            modelCache,
        )

    fun accepts(name: String): Boolean =
        name in required ||
            name == libraries ||
            (name.startsWith(modulePrefix) && name.endsWith(".xml") && '/' !in name.removePrefix(modulePrefix))

    /**
     * A valid archive can arrive before its dependencies. Opening a model with missing libraries makes IntelliJ discard
     * their index entries before Gradle can recreate them. In that case transfer the portable index alone. Only probe
     * JARs under this workspace's admitted Gradle cache. The Host checks the actual imported model.
     */
    fun prepared(system: Path, project: IndexProject, gradleHome: Path): IndexProjectFiles? =
        verified(system, project)?.takeIf { librariesPresent(system, it, gradleHome) }

    private fun librariesPresent(system: Path, files: IndexProjectFiles, gradleHome: Path): Boolean =
        libraryJars(system, files, gradleHome).all { jar ->
            when (jar) {
                is CacheJar.Located -> Files.isRegularFile(jar.path, NOFOLLOW_LINKS)
                CacheJar.Outside -> true
                CacheJar.Unverifiable -> false
            }
        }

    /** A stopped donor's complete model. Unlike an archive, live storage may hold unselected files. */
    fun relocatable(system: Path, gradleHome: Path): IndexProjectFiles? =
        select(system)?.takeIf { librariesPresent(system, it, gradleHome) }

    /**
     * Where [name], one of this layout's project files, lies in [target]'s layout. The workspace model cache holds
     * absolute paths in a binary form that nothing here rewrites, so it stays with its root: IntelliJ loads the modules
     * from the module files instead.
     */
    fun relocated(name: String, target: IndexProjectLayout): ProjectFilePlacement =
        when {
            name == modelCache -> ProjectFilePlacement.RootBound
            name.startsWith("$cache/") -> ProjectFilePlacement.Moved(target.cache + name.removePrefix(cache))
            name.startsWith("$idea/") -> ProjectFilePlacement.Moved(target.idea + name.removePrefix(idea))
            else -> ProjectFilePlacement.Foreign
        }

    /**
     * Identifies the Gradle cache JARs of a complete model's project and module libraries. A saved index compares this
     * value with its donor's to learn whether the donor imported other dependencies. Paths are relative to the cache,
     * so worktrees with the same dependencies agree. Null when the model is incomplete or a JAR cannot be located.
     */
    fun libraryRoots(system: Path, gradleHome: Path): LibraryRoots? {
        val files = select(system) ?: return null
        val cache = gradleHome.resolve("caches")
        val jars = sortedSetOf<String>()
        for (jar in libraryJars(system, files, gradleHome)) {
            when (jar) {
                is CacheJar.Located -> jars.add(cache.relativize(jar.path).toString())
                CacheJar.Outside -> Unit
                CacheJar.Unverifiable -> return null
            }
        }
        return LibraryRoots(sha256Text(jars.joinToString("\n")))
    }

    /** A module can declare its own libraries instead of using the project library table. */
    private fun libraryJars(system: Path, files: IndexProjectFiles, gradleHome: Path): Sequence<CacheJar> =
        files.names
            .asSequence()
            .filter { it == libraries || it.startsWith(modulePrefix) }
            .flatMap { name ->
                val document = projectXml(system.resolve(name), if (name == libraries) "component" else "module")
                document?.cacheJars(gradleHome) ?: sequenceOf(CacheJar.Unverifiable)
            }

    /** Where a library JAR root that IntelliJ recorded lies relative to the admitted Gradle cache. */
    private sealed interface CacheJar {
        /** A normalized path beneath the cache. */
        data class Located(val path: Path) : CacheJar

        /** Outside the cache, such as an unbuilt project output. Gradle does not recreate it. */
        data object Outside : CacheJar

        /** A path escaping the cache or a macro that can hide a cache JAR. */
        data object Unverifiable : CacheJar
    }

    /** Resolves the binary JAR roots of [this] document that IntelliJ recorded beneath the Gradle cache. */
    private fun Element.cacheJars(gradleHome: Path): Sequence<CacheJar> {
        val cache = gradleHome.resolve("caches")
        val prefixes = listOf("jar://$cache/", "jar://\$PROJECT_DIR$/${root.relativize(cache)}/")
        return descendants("CLASSES")
            .asSequence()
            .flatMap { it.children() }
            .map { it.getAttribute("url") }
            .filter { it.endsWith(".jar!/", ignoreCase = true) }
            .map { url ->
                val prefix = prefixes.firstOrNull(url::startsWith)
                when {
                    prefix != null -> {
                        val jar = cache.resolve(url.removePrefix(prefix).removeSuffix("!/"))
                        if (jar.startsWith(cache) && jar.normalize() == jar) CacheJar.Located(jar)
                        else CacheJar.Unverifiable
                    }
                    // A private Gradle home lies under the Host's user home, so this macro can hide a cache JAR.
                    url.startsWith(USER_HOME_JAR) -> CacheJar.Unverifiable
                    else -> CacheJar.Outside
                }
            }
    }

    /** Verify the entire archived payload before publication and again under the snapshot lock before transfer. */
    fun verified(system: Path, project: IndexProject?): IndexProjectFiles? {
        val files = select(system) ?: return null
        if (files.project != project || !files.projected()) return null
        val complete = WORKSPACE_PROJECT_STORAGE.all { storage ->
            Files.walk(system.resolve(storage)).use { paths ->
                paths.allMatch { path ->
                    Files.isDirectory(path, NOFOLLOW_LINKS) || system.relativize(path).toString() in files.names
                }
            }
        }
        return files.takeIf { complete }
    }

    /** Never infer a complete model from project.dat alone. IntelliJ can report CURRENT with zero loaded modules. */
    fun select(system: Path, use: ModelUse = ModelUse.THIS_MACHINE): IndexProjectFiles? {
        if (!regular(system, modules)) return null
        val moduleFiles = moduleFiles(system.resolve(modules)) ?: return null
        val names = (required + moduleFiles).toMutableSet()
        if (!Files.notExists(system.resolve(libraries), NOFOLLOW_LINKS)) names.add(libraries)
        if (moduleFiles.isEmpty() || !names.all { regular(system, it) }) return null
        if (!completeModules(system, moduleFiles, libraries in names)) return null
        val filtered = mutableMapOf<String, ByteArray>()
        for ((file, components) in
            listOf(
                workspace to setOf("PropertiesComponent"),
                tracker to setOf("ExternalSystemProjectTracker"),
                gradle to setOf("GradleSettings"),
                misc to setOf("ExternalStorageConfigurationManager", "ProjectRootManager"),
            )) {
            filtered[file] = projectComponents(system.resolve(file), components, use) ?: return null
        }
        return IndexProjectFiles(
            root = root,
            system = system,
            names = names,
            filtered = filtered,
            checkout = importedCheckout(filtered.getValue(workspace)),
        )
    }

    private fun regular(system: Path, name: String): Boolean {
        val file = system.resolve(name)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || file.toRealPath() != file) return false
        return Files.getOwner(file, NOFOLLOW_LINKS) == Files.getOwner(system, NOFOLLOW_LINKS) && Files.size(file) > 0
    }

    private fun moduleFiles(path: Path): Set<String>? {
        val manager = projectXml(path)?.children()?.singleOrNull() ?: return null
        if (manager.tagName != "component" || manager.getAttribute("name") != "ExternalProjectModuleManager")
            return null
        val modules = manager.children().singleOrNull()?.takeIf { it.tagName == "modules" } ?: return null
        val files = mutableSetOf<String>()
        for (module in modules.children()) {
            if (module.tagName != "module") return null
            val file = moduleFilename(module) ?: return null
            if (!files.add(modulePrefix + file.removeSuffix(".iml") + ".xml")) return null
        }
        return files
    }

    private fun moduleFilename(module: Element): String? {
        val path = module.getAttribute("filepath")
        if (!path.startsWith("\$PROJECT_DIR$/.idea/modules/") || '\\' in path) return null
        if (path.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        if (module.hasAttribute("fileurl") && module.getAttribute("fileurl") != "file://$path") return null
        val file = path.substringAfterLast('/')
        if (!file.endsWith(".iml") || file == ".iml") return null
        return file
    }

    private fun completeModules(system: Path, modules: Set<String>, hasTable: Boolean): Boolean {
        val names = mutableSetOf<String>()
        if (hasTable) {
            val table = projectXml(system.resolve(libraries), "component") ?: return false
            if (table.getAttribute("name") != "libraryTable") return false
            table.descendants("library").mapTo(names) { it.getAttribute("name") }
        }
        for (file in modules) {
            val module = projectXml(system.resolve(file), "module") ?: return false
            val entries = module.moduleOrderEntries() ?: return false
            for (entry in entries) {
                if (
                    entry.getAttribute("type") == "library" &&
                        entry.getAttribute("level") == "project" &&
                        entry.getAttribute("name") !in names
                )
                    return false
            }
        }
        return true
    }
}

internal class IndexProjectFiles(
    val root: Path,
    private val system: Path,
    val names: Set<String>,
    private val filtered: Map<String, ByteArray>,
    /** The checkout of the import, when the Host recorded it. */
    val checkout: CheckoutEvidence?,
) {
    val project = IndexProject(root.toString(), digest())

    fun write(name: String, output: OutputStream) {
        val replacement = filtered[name]
        if (replacement != null) output.write(replacement)
        else Files.newInputStream(system.resolve(name), NOFOLLOW_LINKS).use { it.copyTo(output) }
    }

    private fun digest(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestOutputStream(OutputStream.nullOutputStream(), digest).use { output ->
            for (name in names.sorted()) {
                val size = filtered[name]?.size?.toLong() ?: Files.size(system.resolve(name))
                output.write("$name\u0000$size\u0000".toByteArray())
                write(name, output)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    fun projected(): Boolean = filtered.all { (name, expected) ->
        val path = system.resolve(name)
        Files.size(path) == expected.size.toLong() && Files.readAllBytes(path).contentEquals(expected)
    }
}

private fun projectComponents(path: Path, names: Set<String>, use: ModelUse): ByteArray? {
    val source = projectXml(path) ?: return null
    val document = source.ownerDocument
    val project = document.createElement("project")
    project.setAttribute("version", "4")
    val found = mutableSetOf<String>()
    for (component in source.children()) {
        val name = component.getAttribute("name")
        if (component.tagName != "component" || name !in names) continue
        if (!found.add(name)) return null
        val selected = component.projectComponent(name, use) ?: return null
        project.appendChild(selected)
    }
    if (found != names) return null
    val bytes = ByteArrayOutputStream()
    TransformerFactory.newDefaultInstance().newTransformer().transform(DOMSource(project), StreamResult(bytes))
    return bytes.toByteArray()
}

private fun Element.children() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

private fun Element.projectComponent(name: String, use: ModelUse): Element? {
    val selected = ownerDocument.createElement("component")
    selected.setAttribute("name", name)
    when (name) {
        "PropertiesComponent" -> selected.textContent = importProperty(textContent, use) ?: return null
        "ExternalSystemProjectTracker" -> selected.textContent = textContent
        "ExternalStorageConfigurationManager" -> {
            if (getAttribute("enabled") != "true") return null
            selected.setAttribute("enabled", "true")
        }
        "ProjectRootManager" -> {
            // A missing SDK can pass the Gradle freshness check while leaving inherited JDKs unbound.
            if (getAttribute("project-jdk-name").isBlank() || getAttribute("project-jdk-type") != "JavaSDK") return null
            for (key in listOf("version", "default", "languageLevel", "project-jdk-name", "project-jdk-type")) {
                if (hasAttribute(key)) selected.setAttribute(key, getAttribute(key))
            }
        }
        "GradleSettings" -> selected.appendChild(gradleLink() ?: return null)
    }
    return selected
}

/** An empty module file can load without an error while silently losing all of its source roots. */
private fun Element.moduleOrderEntries(): List<Element>? {
    val roots =
        children().singleOrNull { it.tagName == "component" && it.getAttribute("name") == "NewModuleRootManager" }
    return roots?.children()?.filter { it.tagName == "orderEntry" }?.takeIf { it.isNotEmpty() }
}

private fun Element.descendants(name: String): List<Element> {
    val elements = getElementsByTagName(name)
    return (0 until elements.length).map { elements.item(it) as Element }
}

/** A managed Host links one root. GradleSettings may also contain user-specific service options. */
private fun Element.gradleLink(): Element? {
    val links = children().singleOrNull { it.getAttribute("name") == "linkedExternalProjectsSettings" } ?: return null
    val settings = links.children().singleOrNull { it.tagName == "GradleProjectSettings" } ?: return null
    val options = settings.children().filter { it.tagName == "option" }
    val root = options.singleOrNull { it.getAttribute("name") == "externalProjectPath" } ?: return null
    if (root.getAttribute("value") != "\$PROJECT_DIR$") return null
    val link = ownerDocument.createElement("option")
    link.setAttribute("name", "linkedExternalProjectsSettings")
    val project = ownerDocument.createElement("GradleProjectSettings")
    link.appendChild(project)
    for (option in options) {
        val name = option.getAttribute("name")
        if (name !in setOf("externalProjectPath", "gradleJvm", "modules")) continue
        val selected = ownerDocument.createElement("option")
        selected.setAttribute("name", name)
        if (name == "modules") {
            val modules = ownerDocument.createElement("set")
            for (module in option.descendants("option")) {
                val value = module.getAttribute("value")
                val entry = ownerDocument.createElement("option")
                entry.setAttribute("value", value)
                modules.appendChild(entry)
            }
            selected.appendChild(modules)
        } else selected.setAttribute("value", option.getAttribute("value"))
        project.appendChild(selected)
    }
    return link
}

private fun importedCheckout(workspace: ByteArray): CheckoutEvidence? =
    projectXml(workspace.inputStream(), "project")
        ?.children()
        ?.singleOrNull { it.getAttribute("name") == "PropertiesComponent" }
        ?.let { importedCheckoutOf(it.textContent) }

private fun projectXml(path: Path, tag: String = "project"): Element? =
    if (Files.size(path) > MAX_PROJECT_XML_BYTES) null
    else Files.newInputStream(path, NOFOLLOW_LINKS).use { projectXml(it, tag) }

private fun projectXml(source: InputStream, tag: String): Element? {
    val factory = DocumentBuilderFactory.newDefaultInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.isExpandEntityReferences = false
    factory.setAttribute("jdk.xml.maxElementDepth", "128")
    val builder = factory.newDocumentBuilder().apply { setErrorHandler(DefaultHandler()) }
    return try {
        builder.parse(source).documentElement.takeIf { it.tagName == tag }
    } catch (_: SAXException) {
        null
    }
}

private const val MAX_PROJECT_XML_BYTES = 16L * 1024 * 1024
