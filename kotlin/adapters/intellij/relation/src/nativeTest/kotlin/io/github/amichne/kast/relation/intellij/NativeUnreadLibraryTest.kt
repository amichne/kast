package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.org.objectweb.asm.AnnotationVisitor
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.ClassVisitor
import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.Opcodes

/**
 * One module can read a library, and another module with the same dependency cannot, because its copy is missing or
 * damaged. The calls of the second module do not resolve. A read of a library function must name them, because "no use"
 * is not proved there.
 */
class NativeUnreadLibraryTest : NativeLibraryFixture() {
    override val fixtureSdkName = "unread-library-jdk"

    fun testEachCallOfAModuleThatCannotReadTheLibraryIsNamed() {
        assertEquals(emptyList<String>(), blindFixture().unnamed(OPEN_SITES + WRONG_TARGET_SITES))
    }

    fun testACallThatNamesAnotherFunctionLeavesTheAnswerComplete() {
        val fixture = blindFixture()
        val wrong = OTHER_SITES.flatMap { site ->
            fixture.reads(site).filterNot { it is RelationCompilation.Complete }.map { "$site: $it" }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** K2 reads no declaration from a class file whose metadata is of a later Kotlin version. */
    fun testEachKotlinCallOfALibraryWithNewerMetadataIsNamed() {
        val stdlib = kotlinStdlib()
        val fixture = blindFixture(rewritten(stdlib, "newer.jar", change = ::withNewerMetadata))
        assertEquals(emptyList<String>(), fixture.unnamed(OPEN_SITES.filter { it.subject in KOTLIN_FUNCTIONS }))
    }

    fun testEachCallOfALibraryWithDamagedClassesIsNamed() {
        val door = compiledLibrary(LIBRARY).resolve("library.jar")
        val fixture = blindFixture(rewritten(door, "damaged.jar") { it.copyOf(it.size / 2) })
        assertEquals(emptyList<String>(), fixture.unnamed(OPEN_SITES.filter { it.subject !in KOTLIN_FUNCTIONS }))
    }

    /** The module can read `Gate`, but not its superclass, which is in another library. */
    fun testACallThroughAClassWithoutItsSuperclassIsNamed() {
        val doors = compiledLibrary(LIBRARY).resolve("library.jar")
        val fixture = blindFixture(rewritten(doors, "gate.jar", { "Gate" in it }) { it })
        assertEquals(emptyList<String>(), fixture.unnamed(GATE_SITES))
    }

    private fun BlindFixture.unnamed(sites: List<BlindSite>): List<String> = sites.flatMap { site ->
        reads(site)
            .filterNot { it.omitted() == listOf(site.source.indexOf(MARK)) }
            .map { "$site: ${it.omitted()} in $it" }
    }

    private fun rewritten(
        archive: Path,
        name: String,
        keeps: (String) -> Boolean = { true },
        change: (ByteArray) -> ByteArray,
    ): Path {
        val target = createTempDirectory().toPath().resolve(name)
        val classes =
            JarFile(archive.toFile()).use { source ->
                source
                    .entries()
                    .asSequence()
                    .filter { it.name.endsWith(".class") && keeps(it.name) }
                    .associate { it.name to change(source.getInputStream(it).readBytes()) }
            }
        JarOutputStream(Files.newOutputStream(target)).use { output ->
            for ((entry, content) in classes) {
                output.putNextEntry(JarEntry(entry))
                output.write(content)
                output.closeEntry()
            }
        }
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target))
        return target
    }

    private fun kotlinStdlib(): Path =
        Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")

    /** The uses, and the callers of a function. */
    private fun BlindFixture.reads(site: BlindSite): List<RelationCompilation> {
        ApplicationManager.getApplication().invokeAndWait {
            write(kotlin, if (site.language == BlindLanguage.KOTLIN) site.text else "")
            write(java, if (site.language == BlindLanguage.JAVA) site.text else "")
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return listOfNotNull(
                RelationMeaning.References,
                RelationMeaning.Callers.takeIf { site.subject != WIDTH },
            )
            .map { meaning ->
                fixture.read(meaning) { subject(site.subject) }
            }
    }

    private fun write(file: VirtualFile, text: String) =
        WriteCommandAction.runWriteCommandAction(project) { file.setBinaryContent(text.toByteArray()) }

    private fun RelationCompilation.omitted(): List<Int> =
        when (this) {
            is RelationCompilation.Complete -> emptyList()
            is RelationCompilation.Qualified -> batch.unresolved()
            is RelationCompilation.Rejected -> error("The read was rejected: $this")
        }

    private fun RelationBatch.unresolved(): List<Int> =
        omissions
            .filter { it.reason == RelationLimitation.UNRESOLVED_TARGET }
            .flatMap { it.samples.locations }
            .map { it.range.startInclusive }

    private fun subject(name: String): PsiNamedElement {
        val everything = GlobalSearchScope.allScope(project)
        return when (val owner = name.substringBefore('#', "")) {
            "" ->
                KotlinTopLevelFunctionFqnNameIndex.get(name, project, everything).first {
                    it.isBinaryDeclaration() && it.valueParameters.none { parameter -> parameter.isVarArg }
                }
            else ->
                checkNotNull(JavaPsiFacade.getInstance(project).findClass(owner, everything)).let { type ->
                    val member = name.substringAfter('#')
                    type.findFieldByName(member, false) ?: type.findMethodsByName(member, false).single()
                }
        }
    }

    /** The main module reads the library. The module `blind` has a JDK and the [copies] that it cannot read. */
    private fun blindFixture(vararg copies: Path): BlindFixture {
        val library = compiledLibrary(LIBRARY).resolve("library.jar")
        lateinit var fixture: BlindFixture
        ApplicationManager.getApplication().invokeAndWait {
            val single = prepareReferenceFixture()
            ModuleRootModificationUtil.updateModel(module) { it.addLibraries(listOf(library, kotlinStdlib())) }
            val source = blindModule(copies.toList())
            val (kotlin, java) =
                WriteCommandAction.writeCommandAction(project).compute<List<VirtualFile>, RuntimeException> {
                    listOf("Blind.kt", "Blind.java").map { source.createChildData(this, it) }
                }
            val both =
                NativeReferenceFixture(
                    project = project,
                    target = single.target,
                    callerFile = single.callerFile,
                    request = single.request,
                    model = single.modelWith(source),
                )
            fixture = BlindFixture(both, kotlin, java)
        }
        return fixture
    }

    private fun blindModule(copies: List<Path>): VirtualFile {
        val source =
            WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                getOrCreateProjectBaseDir().createChildDirectory(this, "blind")
            }
        ModuleRootModificationUtil.updateModel(createModule("blind")) { model ->
            model.sdk = ModuleRootManager.getInstance(module).sdk
            model.addContentEntry(source).addSourceFolder(source, false)
            model.addLibraries(copies)
        }
        return source
    }

    private fun ModifiableRootModel.addLibraries(archives: List<Path>) {
        for (archive in archives) {
            val roots = moduleLibraryTable.createLibrary(archive.fileName.toString()).modifiableModel
            roots.addRoot("jar://$archive!/", OrderRootType.CLASSES)
            roots.commit()
        }
    }

    private fun NativeReferenceFixture.modelWith(blind: VirtualFile) =
        WorkspaceSearchScopeModel.compile(
            request.subject.lease.workspaceRoot,
            ImportedWorkspaceModelState.COMPLETE,
            listOf(boundary(module.name, ":main", callerFile.parent), boundary("blind", ":blind", blind)),
        )

    private fun boundary(moduleName: String, path: String, source: VirtualFile) =
        WorkspaceSourceRootBoundary(
            ideaModuleName = moduleName,
            linkedBuildRoot = getOrCreateProjectBaseDir().toNioPath(),
            gradleProjectPath = path,
            sourceSetName = "main",
            sourceRoot = source.toNioPath(),
            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )

    private class BlindFixture(val fixture: NativeReferenceFixture, val kotlin: VirtualFile, val java: VirtualFile)
}

private enum class BlindLanguage {
    KOTLIN,
    JAVA,
}

/** One file of the module without the library. [source] has [MARK] before the name that must be reported. */
private data class BlindSite(val subject: String, val language: BlindLanguage, val source: String) {
    val text = source.replace(MARK, "")
}

private fun withNewerMetadata(classFile: ByteArray): ByteArray {
    val writer = ClassWriter(0)
    val versions =
        object : ClassVisitor(Opcodes.API_VERSION, writer) {
            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor {
                val written = super.visitAnnotation(descriptor, visible)
                return if (descriptor == "Lkotlin/Metadata;") NewerMetadata(written) else written
            }
        }
    ClassReader(classFile).accept(versions, 0)
    return writer.toByteArray()
}

private class NewerMetadata(written: AnnotationVisitor) : AnnotationVisitor(Opcodes.API_VERSION, written) {
    override fun visit(name: String, value: Any) =
        super.visit(name, if (name == "mv") intArrayOf(LATER_KOTLIN, 0, 0) else value)
}

private const val LATER_KOTLIN = 9

private const val MARK = "|"

private const val OPEN = "library.Door#open"
private const val KNOCK = "library.Door#knock"
private const val WIDTH = "library.Door#WIDTH"
private const val SHUT = "library.Door#shut"
private const val TOP_LEVEL = "kotlin.collections.listOfNotNull"
private const val EXTENSION = "kotlin.text.trimIndent"

private val KOTLIN_FUNCTIONS = setOf(TOP_LEVEL, EXTENSION)

private val LIBRARY =
    mapOf(
        "Door.java" to
            """
            package library;
            public class Door {
                public static final int WIDTH = 1;
                public Door(String name) {}
                public static Door open(String name) { return new Door(name); }
                public void shut() {}
                public void knock(String name) {}
            }
            """
                .trimIndent(),
        "Gate.java" to
            """
            package library;
            public class Gate extends Door {
                public Gate() { super("gate"); }
                public void knock(int times) {}
            }
            """
                .trimIndent(),
    )

private fun kotlinSite(subject: String, body: String) =
    BlindSite(subject, BlindLanguage.KOTLIN, "package blind\n$body\n")

private fun javaSite(subject: String, body: String, imports: String = "import library.Door;") =
    BlindSite(subject, BlindLanguage.JAVA, "package blind;\n$imports\nclass Blind { $body }\n")

private const val OWN_DOOR = "import library.Door\nclass Mine : Door(\"a\")"

private val OPEN_SITES =
    listOf(
        kotlinSite(OPEN, "import library.Gate.|open as start\nfun use() = start(\"a\")"),
        kotlinSite(OPEN, "import library.Door\nfun use() = Door.|open(\"a\")"),
        kotlinSite(OPEN, "fun use() = library.Door.|open(\"a\")"),
        kotlinSite(OPEN, "import library.Door\nval use = Door::|open"),
        kotlinSite(OPEN, "import library.Door as Gate\nfun use() = Gate.|open(\"a\")"),
        kotlinSite(OPEN, "import library.Door\nclass Mine : Door(\"a\") { fun use() = |open(\"a\") }"),
        kotlinSite(SHUT, "import library.Door\nfun use(door: Door) = door.|shut()"),
        kotlinSite(SHUT, "import library.Door\nclass Mine : Door(\"a\") { fun use() = |shut() }"),
        kotlinSite(SHUT, "import library.Door\nclass Mine : Door(\"a\")\nfun use(mine: Mine) = mine.|shut()"),
        kotlinSite(WIDTH, "import library.Door\nfun use() = Door.|WIDTH"),
        kotlinSite(TOP_LEVEL, "fun use() = |listOfNotNull(\"a\")"),
        kotlinSite(TOP_LEVEL, "fun use() = kotlin.collections.|listOfNotNull(\"a\")"),
        kotlinSite(TOP_LEVEL, "import kotlin.collections.|listOfNotNull as some\nfun use() = some(\"a\")"),
        kotlinSite(EXTENSION, "fun use() = \"a\".|trimIndent()"),
        kotlinSite(EXTENSION, "fun use(text: java.io.File) = text.name.|trimIndent()"),
        javaSite(OPEN, "Object use() { return Door.|open(\"a\"); }"),
        javaSite(OPEN, "Object use() { return library.Door.|open(\"a\"); }", imports = ""),
        javaSite(OPEN, "Object use() { return |open(\"a\"); }", imports = "import static library.Door.*;"),
        javaSite(OPEN, "java.util.function.Function<String, Object> use() { return Door::|open; }"),
        javaSite(WIDTH, "int use() { return Door.|WIDTH; }"),
        javaSite(SHUT, "void use(Door door) { door.|shut(); }"),
        javaSite(SHUT, "static class Mine extends Door {} void use(Mine mine) { mine.|shut(); }"),
        javaSite(SHUT, "static class Mine extends Door { void use() { |shut(); } }"),
        javaSite(
            TOP_LEVEL,
            "Object use() { return CollectionsKt.|listOfNotNull(\"a\"); }",
            imports = "import kotlin.collections.CollectionsKt;",
        ),
    )

/** Each name resolves, but only because the module does not see the function that the compiler selects. */
private val WRONG_TARGET_SITES =
    listOf(
        kotlinSite(KNOCK, "$OWN_DOOR { fun knock(times: Int) = times\nfun use() = |knock(\"a\") }"),
        kotlinSite(KNOCK, "$OWN_DOOR { fun knock(times: Int) = times }\nfun use(mine: Mine) = mine.|knock(\"a\")"),
        kotlinSite(KNOCK, "$OWN_DOOR { fun use() = |knock(\"a\") }\nfun knock(name: String) = name"),
        kotlinSite(KNOCK, "import library.Door\nfun Door.use() = |knock(\"a\")\nfun knock(name: String) = name"),
        kotlinSite(
            KNOCK,
            "import library.Door\nfun Any.knock(name: String) = name\n" +
                "fun use(door: Any) = if (door is Door) door.|knock(\"a\") else \"\"",
        ),
        kotlinSite(KNOCK, "import library.enter\nfun knock(name: String) = name\nval use = enter { |knock(\"a\") }"),
        kotlinSite(
            EXTENSION,
            "import kotlin.text.trimIndent\nfun Any.trimIndent() = this\nfun use() = \"a\".|trimIndent()",
        ),
        kotlinSite(EXTENSION, "import kotlin.text.*\nfun Any.trimIndent() = this\nfun use() = \"a\".|trimIndent()"),
        BlindSite(
            EXTENSION,
            BlindLanguage.KOTLIN,
            "package kotlin.text\nfun Any.trimIndent() = this\nfun use() = \"a\".|trimIndent()\n",
        ),
        javaSite(KNOCK, "static class Mine extends Door { void knock(int times) {} void use() { |knock(\"a\"); } }"),
        javaSite(
            KNOCK,
            "static class Mine extends Door { void knock(int times) {} } void use(Mine mine) { mine.|knock(\"a\"); }",
        ),
        javaSite(KNOCK, "void knock(String name) {} class Mine extends Door { void use() { |knock(\"a\"); } }"),
    )

private val GATE_SITES =
    listOf(
        kotlinSite(KNOCK, "import library.Gate\nfun use(gate: Gate) = gate.|knock(\"a\")"),
        kotlinSite(KNOCK, "import library.Gate\nfun use(gate: Gate) = gate::|knock"),
        kotlinSite(KNOCK, "import library.Gate\nclass Mine : Gate() { fun use() = |knock(\"a\") }"),
        kotlinSite(OPEN, "import library.Gate\nfun use() = Gate.|open(\"a\")"),
        javaSite(KNOCK, "void use(Gate gate) { gate.|knock(\"a\"); }", imports = "import library.Gate;"),
        javaSite(OPEN, "Object use() { return Gate.|open(\"a\"); }", imports = "import library.Gate;"),
    )

private val OTHER_SITES =
    listOf(
        kotlinSite(
            KNOCK,
            "import missing.Thing\nclass Other { fun knock(name: String) = name }\n" +
                "fun use(other: Other) = other.knock(\"a\")",
        ),
        kotlinSite(
            KNOCK,
            "import missing.Thing\nclass Other { fun knock(name: String) = name\nfun use() = knock(\"a\") }",
        ),
        kotlinSite(KNOCK, "import java.util.*\nfun knock(name: String) = name\nfun use() = knock(\"a\")"),
        kotlinSite(OPEN, "class Other { fun open(name: String) = name }\nfun use(other: Other) = other.open(\"a\")"),
        kotlinSite(OPEN, "import library.Door\nfun use() = Door.open()"),
        kotlinSite(OPEN, "// Door.open(\"a\")\nval text = \"Door.open(a)\""),
        kotlinSite(TOP_LEVEL, "fun listOfNotNull(name: String) = name\nfun use() = listOfNotNull(\"a\")"),
        kotlinSite(TOP_LEVEL, "import other.listOfNotNull as some\nfun use() = some(\"a\")"),
        kotlinSite(EXTENSION, "fun String.trimIndent() = this\nfun use() = \"a\".trimIndent()"),
        javaSite(OPEN, "Object open(String name) { return name; } Object use() { return open(\"a\"); }"),
        javaSite(SHUT, "static class Other { void shut() {} } void use(Other other) { other.shut(); }"),
    )
