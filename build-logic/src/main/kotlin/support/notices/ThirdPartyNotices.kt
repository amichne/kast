package support.notices

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The checked-in declaration of each third-party library in one shipped product. */
@Serializable
internal data class ThirdPartyNoticesDocument(val product: String, val components: List<ComponentDocument>)

@Serializable
internal data class ComponentDocument(
    val name: String,
    val homepage: String,
    val modules: List<LibraryModule>,
    val terms: TermsDocument,
)

/** A Maven module without its version: `group:name`. */
@Serializable
@JvmInline
internal value class LibraryModule(val value: String)

/** A license whose full text the product carries once for all its components. */
@Serializable
internal enum class SharedLicense(val title: String, val fileName: String) {
    APACHE_2_0("Apache License 2.0", "Apache-2.0.txt"),
    LGPL_2_1("GNU Lesser General Public License 2.1", "LGPL-2.1.txt"),
}

@Serializable
internal sealed interface TermsDocument {
    /** The library's own jar carries its license files. */
    @Serializable
    @SerialName("IN_JAR")
    data class InJar(val license: String, val entries: List<String>) : TermsDocument

    /** The component's notices, and one of the full texts at the end of the file. */
    @Serializable
    @SerialName("SHARED_LICENSE")
    data class Shared(val license: SharedLicense, val copyright: List<String>, val texts: List<String>) : TermsDocument

    /** A license text that names its own copyright holder. */
    @Serializable
    @SerialName("OWN_TEXT")
    data class Own(val license: String, val texts: List<String>) : TermsDocument
}

/** One library jar that a product ships, with the entry names of the jar. */
internal data class LibraryFacts(val module: LibraryModule, val version: String, val entries: Set<String>)

internal sealed interface NoticeProblem {
    data class Undeclared(val module: LibraryModule) : NoticeProblem
    data class NotShipped(val module: LibraryModule) : NoticeProblem
    data class DeclaredTwice(val module: LibraryModule) : NoticeProblem
    data class MissingEntry(val module: LibraryModule, val entry: String) : NoticeProblem
    data class MissingText(val fileName: String) : NoticeProblem
}

internal sealed interface NoticesResult {
    data class Rendered(val text: String) : NoticesResult
    data class Rejected(val problems: List<NoticeProblem>) : NoticesResult
}

/** The verbatim texts by file name. */
internal data class LicenseTexts(val licenses: Map<String, String>, val components: Map<String, String>)

internal fun renderNotices(
    document: ThirdPartyNoticesDocument,
    libraries: List<LibraryFacts>,
    texts: LicenseTexts,
): NoticesResult {
    val problems = moduleProblems(document, libraries) + document.components.flatMap { component ->
        termsProblems(component, libraries.filter { it.module in component.modules }, texts)
    }
    return if (problems.isEmpty()) {
        NoticesResult.Rendered(noticesText(document, libraries, texts))
    } else {
        NoticesResult.Rejected(problems.distinct())
    }
}

private fun moduleProblems(document: ThirdPartyNoticesDocument, libraries: List<LibraryFacts>): List<NoticeProblem> {
    val declared = document.components.flatMap { it.modules }
    val shipped = libraries.map { it.module }.toSet()
    return (shipped - declared.toSet()).map(NoticeProblem::Undeclared) +
        (declared.toSet() - shipped).map(NoticeProblem::NotShipped) +
        declared.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.map(NoticeProblem::DeclaredTwice)
}

private fun termsProblems(
    component: ComponentDocument,
    libraries: List<LibraryFacts>,
    texts: LicenseTexts,
): List<NoticeProblem> = when (val terms = component.terms) {
    is TermsDocument.InJar -> libraries.flatMap { library ->
        (terms.entries - library.entries).map { NoticeProblem.MissingEntry(library.module, it) }
    }
    is TermsDocument.Shared -> (listOf(terms.license.fileName) - texts.licenses.keys).map(NoticeProblem::MissingText) +
        (terms.texts - texts.components.keys).map(NoticeProblem::MissingText)
    is TermsDocument.Own -> (terms.texts - texts.components.keys).map(NoticeProblem::MissingText)
}

private val RULE = "=".repeat(80)

private fun noticesText(
    document: ThirdPartyNoticesDocument,
    libraries: List<LibraryFacts>,
    texts: LicenseTexts,
): String = buildString {
    appendLine("Third-party notices for the libraries of a Kast product")
    appendLine()
    appendLine("${document.product} contains the unmodified libraries below, with their license terms.")
    appendLine("Other files of a Kast product have their own terms.")
    for (component in document.components) {
        appendLine().appendLine(RULE).appendLine(component.name).appendLine(component.homepage)
        val shipped = libraries.filter { it.module in component.modules }
            .sortedBy { "${it.module.value}:${it.version}" }
        shipped.forEach { appendLine("  ${it.module.value}:${it.version}") }
        appendLine()
        appendTerms(component.terms, shipped, texts)
    }
    for (license in document.components.flatMap { sharedLicenses(it.terms) }.distinct().sorted()) {
        appendLine().appendLine(RULE).appendLine(license.title).appendLine()
        appendLine(texts.licenses.getValue(license.fileName).trimEnd())
    }
}

private fun sharedLicenses(terms: TermsDocument): List<SharedLicense> = when (terms) {
    is TermsDocument.InJar, is TermsDocument.Own -> emptyList()
    is TermsDocument.Shared -> listOf(terms.license)
}

private fun StringBuilder.appendTerms(terms: TermsDocument, shipped: List<LibraryFacts>, texts: LicenseTexts) {
    when (terms) {
        is TermsDocument.InJar -> {
            appendLine("License: ${terms.license}. The terms are in each jar:")
            terms.entries.forEach { appendLine("  $it") }
        }
        is TermsDocument.Shared -> {
            appendLine("License: ${terms.license.title}. The full text is at the end of this file.")
            when (terms.license) {
                SharedLicense.APACHE_2_0 -> Unit
                SharedLicense.LGPL_2_1 -> shipped.forEach { appendLine("Source code: ${it.sourceArchive()}") }
            }
            terms.copyright.forEach(::appendLine)
            appendTexts(terms.texts, texts)
        }
        is TermsDocument.Own -> {
            appendLine("License: ${terms.license}")
            appendTexts(terms.texts, texts)
        }
    }
}

private fun StringBuilder.appendTexts(names: List<String>, texts: LicenseTexts) {
    names.forEach { name -> appendLine().appendLine(texts.components.getValue(name).trim('\n')) }
}

private fun LibraryFacts.sourceArchive(): String {
    val (group, name) = module.value.split(':', limit = 2)
    return "https://repo1.maven.org/maven2/${group.replace('.', '/')}/$name/$version/$name-$version-sources.jar"
}
