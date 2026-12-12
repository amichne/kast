package support.tasks.nativefixtures

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * Check the declared JUnit 3 fixture identities before starting their IDE. A matching declaration
 * never substitutes for JUnit execution, which also accounts for failures, skips and inherited tests.
 */
fun Project.checkSemanticDeclarations(classes: FileCollection, includes: List<String>) {
    val manifest = isolated.rootProject.projectDirectory.file("config/kotlin-semantic-coverage/cases.tsv")
    val owner = path
    val declarations = tasks.register("verifySemanticDeclarations", VerifySemanticDeclarations::class.java) {
        group = "verification"
        description = "Checks the semantic case identities against compiled native fixture declarations."
        classFiles.from(classes.asFileTree.matching { include("**/*.class") })
        patterns.set(includes)
        cases.set(manifest)
        module.set(owner)
    }
    tasks.matching { it.name in setOf("check", "scopedCheck", "semanticCoverageFixtureTest") }.configureEach {
        dependsOn(declarations)
    }
}

@DisableCachingByDefault(because = "An inexpensive comparison of compiled declarations with a checked-in manifest")
abstract class VerifySemanticDeclarations : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classFiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val cases: RegularFileProperty

    @get:Input abstract val patterns: ListProperty<String>
    @get:Input abstract val module: Property<String>

    @TaskAction
    fun verify() {
        val issues = declarationIssues(
            module.get(), patterns.get(), cases.get().asFile.readLines(),
            classFiles.asSequence().map { it.readBytes() },
        )
        check(issues.isEmpty()) {
            "Review semantic case identities and their oracles in ${cases.get().asFile.name}:\n" + issues.joinToString("\n")
        }
    }
}

internal fun declarationIssues(
    owner: String,
    patterns: List<String>,
    rows: List<String>,
    classes: Sequence<ByteArray>,
): List<String> {
    val header = rows.first().split('\t')
    val module = header.indexOf("verification_owner")
    val result = header.indexOf("test_result_id")
    require(module >= 0 && result >= 0) { "Missing semantic case columns" }
    val entries = rows.drop(1).map { it.split('\t') }.filter { it[module] == owner }.map { it[result] }
    require(entries.isNotEmpty()) { "No semantic cases for $owner" }
    val expected = entries.toSet()
    require(expected.size == entries.size) { "Duplicate semantic case identity for $owner" }
    val filters = patterns.map(::parseFilter)
    require(filters.isNotEmpty()) { "No declared semantic filters for $owner" }
    val declared = sortedSetOf<String>()
    for (bytes in classes) {
        val reader = ClassReader(bytes)
        val name = reader.className.replace('/', '.')
        val selected = filters.filter { name.endsWith(it.classSuffix) }
        if (selected.isNotEmpty()) {
            val visitor = DeclarationVisitor(name, selected, declared)
            reader.accept(visitor, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
    }
    return (expected - declared).sorted().map { "Missing declaration $it" } +
        (declared - expected).sorted().map { "Unlisted declaration $it" }
}

// These suites use only suffix matches on classes and exact method names. Reject new forms until reviewed.
private data class FixtureFilter(val classSuffix: String, val method: String)

private val pattern = Regex("""\*([A-Za-z0-9_]+)(?:\.(test[A-Za-z0-9_]+))?""")

private fun parseFilter(value: String): FixtureFilter {
    val match = requireNotNull(pattern.matchEntire(value)) { "Unsupported semantic fixture filter $value" }
    return FixtureFilter(match.groupValues[1], match.groupValues[2])
}

private class DeclarationVisitor(
    private val suite: String,
    private val filters: List<FixtureFilter>,
    private val declarations: MutableSet<String>,
) : ClassVisitor(Opcodes.ASM9) {
    override fun visitMethod(
        access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
    ): MethodVisitor? {
        val instance = access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC) == Opcodes.ACC_PUBLIC
        if (instance && name.startsWith("test") && descriptor == "()V" && filters.any { it.method.isEmpty() || it.method == name }) {
            require(declarations.add("$suite#$name")) { "Duplicate compiled declaration $suite#$name" }
        }
        return null
    }
}
