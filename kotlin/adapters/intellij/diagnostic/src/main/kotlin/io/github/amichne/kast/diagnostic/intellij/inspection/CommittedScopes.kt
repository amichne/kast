package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.JDOMUtil
import com.intellij.packageDependencies.DependencyValidationManager
import com.intellij.psi.search.scope.packageSet.InvalidPackageSet
import com.intellij.psi.search.scope.packageSet.NamedPackageSetReference
import com.intellij.psi.search.scope.packageSet.NamedScopesHolder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import org.jdom.Element
import org.jdom.JDOMException

/**
 * Gives [project] the named scopes that the repository at [root] shares in `.idea/scopes`. A managed Host keeps the
 * metadata of IntelliJ outside the repository, so IntelliJ does not read them there.
 *
 * A file that Kast cannot read defines no scope. An inspection that needs the scope is then a gap.
 */
fun loadCommittedScopes(project: Project, root: Path) {
    val committed = scopeFiles(root).flatMap(::scopes)
    val manager = DependencyValidationManager.getInstance(project)
    val loaded = manager.editableScopes.map { it.scopeId to it.value?.text.orEmpty() }
    if (committed.map { it.getAttributeValue(NAME) to it.getAttributeValue(PATTERN) } != loaded)
        manager.loadState(Element("component").addContent(committed.map { it.clone() }))
}

private fun scopeFiles(root: Path): List<Path> {
    val directory = root.resolve(".idea/scopes")
    return try {
        if (directory.isDirectory()) directory.listDirectoryEntries().filter { it.extension == "xml" }.sorted()
        else emptyList()
    } catch (_: IOException) {
        emptyList()
    }
}

private fun scopes(file: Path): List<Element> =
    try {
        Files.newInputStream(file)
            .use { JDOMUtil.load(it) }
            .getChildren("scope")
            .filter {
                it.getAttributeValue(NAME) != null && it.getAttributeValue(PATTERN) != null
            }
    } catch (_: JDOMException) {
        emptyList()
    } catch (_: IOException) {
        emptyList()
    }

/**
 * IntelliJ gives a scope with a wrong pattern, or with a reference to an absent scope, and it then holds no file. An
 * inspection that depends on such a scope would leave out findings without a word.
 */
internal fun definesScope(project: Project, name: String, above: Set<String> = emptySet()): Boolean {
    val files = NamedScopesHolder.getScope(project, name)?.value
    return files != null &&
        name !in above &&
        !files.anyMatches { part ->
            when (part) {
                is InvalidPackageSet -> true
                is NamedPackageSetReference -> !definesScope(project, part.text.removePrefix("$"), above + name)
                // The platform type is open, and each other part decides by itself.
                else -> false
            }
        }
}

private const val NAME = "name"
private const val PATTERN = "pattern"
