package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex

/**
 * A library can have its source beside its classes, as a JDK has. The platform then navigates from a compiled member to
 * the member in that source, which is not the declaration that a call in the workspace names.
 */
class NativeLibrarySourceSubjectTest : NativeLibraryFixture() {
    override val fixtureSdkName = "library-source-subject-jdk"

    fun testJavaUsesOfACompiledJavaMethodAreFound() {
        val uses = libraryFixture().complete(RelationMeaning.References) { method("open", "java.lang.String") }
        assertEquals(setOf("import", "static import", "qualified", "reference", "link"), uses.sites("open"))
    }

    fun testJavaUsesOfTheOtherOverloadAreFound() {
        val uses = libraryFixture().complete(RelationMeaning.References) { method("open", "int") }
        assertEquals(setOf("import", "number", "link"), uses.sites("open"))
    }

    /** `Door::open` names no caller, so the read stays open. */
    fun testJavaCallersOfACompiledJavaMethodAreFound() {
        val callers = libraryFixture().read(RelationMeaning.Callers) { method("open", "java.lang.String") }.known()
        assertEquals(listOf("imported", "qualified"), callers.facts.map { it.source.name.value }.sorted())
    }

    fun testAJavaReadOfACompiledFieldIsFound() {
        val uses =
            libraryFixture().complete(RelationMeaning.References) {
                checkNotNull(door().findFieldByName("width", false))
            }
        assertEquals(setOf("field"), uses.sites("width"))
    }

    fun testJavaCallsOfACompiledConstructorAreFound() {
        val uses =
            libraryFixture().complete(RelationMeaning.References) {
                door().constructors.single { it.parameterList.parameters.single().type.canonicalText == "int" }
            }
        assertEquals(
            listOf("Door(1) {} /*anonymous*/", "Door(2) /*new*/", "super(3) /*super*/"),
            uses.offsets().map { JAVA.substring(it).substringBefore("*/") + "*/" },
        )
    }

    fun testImplicitJavaCallsOfACompiledMethodAreFound() {
        val fixture = libraryFixture()
        assertEquals(listOf("closed"), fixture.rows("close"))
        assertEquals(listOf("each"), fixture.rows("iterator"))
    }

    fun testAJavaCallOfAMethodFromTwoCompiledTypesIsAUseOfBoth() {
        val fixture = libraryFixture()
        for (owner in listOf("library.Left", "library.Right")) {
            val uses =
                fixture.complete(RelationMeaning.References) { type(owner).findMethodsByName("shared", false).single() }
            assertEquals(owner, setOf("merged"), uses.sites("shared"))
        }
    }

    fun testJavaUsesOfCompiledKotlinDeclarationsAreFound() {
        val fixture = libraryFixture()
        val function =
            fixture.complete(RelationMeaning.References) {
                KotlinTopLevelFunctionFqnNameIndex.get("kotlin.collections.listOfNotNull", project, everything())
                    .first { it.isBinaryDeclaration() && it.valueParameters.none { parameter -> parameter.isVarArg } }
            }
        assertEquals(setOf("kotlin import", "kotlin function"), function.sites("listOfNotNull"))
        val property =
            fixture.read(RelationMeaning.References) {
                KotlinTopLevelPropertyFqnNameIndex.get("kotlin.collections.lastIndex", project, everything()).first {
                    it.isBinaryDeclaration() && it.receiverTypeReference?.text == "kotlin.collections.List<T>"
                }
            }
        assertEquals(listOf(JAVA.indexOf("getLastIndex")), property.known().offsets())
        val getter =
            fixture.read(RelationMeaning.References) {
                KotlinFullClassNameIndex.get("kotlin.Pair", project, everything())
                    .filter { it.isBinaryDeclaration() }
                    .flatMap { it.declarations }
                    .filterIsInstance<PsiNamedElement>()
                    .single { it.name == "first" }
            }
        assertEquals(listOf(JAVA.indexOf("getFirst")), getter.known().offsets())
    }

    /** A `for` loop and a resource also have uses that no search proves for a compiled declaration. */
    private fun NativeReferenceFixture.rows(name: String): List<String> =
        read(RelationMeaning.Callers) { door().findMethodsByName(name, false).single() }
            .known()
            .facts
            .map { it.source.name.value }

    private fun RelationCompilation.known(): RelationBatch =
        when (this) {
            is RelationCompilation.Complete -> batch
            is RelationCompilation.Qualified -> batch
            is RelationCompilation.Rejected -> error("The read has no rows: $this")
        }

    private fun RelationBatch.sites(name: String): Set<String> =
        offsets()
            .map { offset ->
                assertEquals(name, JAVA.substring(offset, offset + name.length))
                JAVA.substring(offset).substringAfter("/*").substringBefore("*/")
            }
            .toSet()

    private fun method(name: String, parameter: String): PsiMethod =
        door().findMethodsByName(name, false).single {
            it.parameterList.parameters.single().type.canonicalText == parameter
        }

    private fun door(): PsiClass = type("library.Door")

    private fun type(name: String): PsiClass {
        val type = checkNotNull(JavaPsiFacade.getInstance(project).findClass(name, everything()))
        assertTrue("$name must be compiled", type is PsiCompiledElement)
        assertFalse("$name must have a source", type.navigationElement is PsiCompiledElement)
        return type
    }

    private fun everything() = GlobalSearchScope.allScope(project)

    private fun libraryFixture(): NativeReferenceFixture {
        val library = compiledLibrary()
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture()
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Use.java").setBinaryContent(JAVA.toByteArray())
            }
            val kotlin = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib")
            ModuleRootModificationUtil.updateModel(module) { model ->
                val roots = model.moduleLibraryTable.createLibrary("with-source").modifiableModel
                roots.addRoot("jar://${library.resolve("library.jar")}!/", OrderRootType.CLASSES)
                roots.addRoot("jar://${library.resolve("library-sources.jar")}!/", OrderRootType.SOURCES)
                roots.addRoot("jar://${kotlin.resolve("kotlin-stdlib.jar")}!/", OrderRootType.CLASSES)
                roots.addRoot("jar://${kotlin.resolve("kotlin-stdlib-sources.jar")}!/", OrderRootType.SOURCES)
                roots.commit()
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }

    private fun compiledLibrary(): Path {
        val root = createTempDirectory().toPath()
        val sources = Files.createDirectories(root.resolve("sources/library"))
        val classes = Files.createDirectories(root.resolve("classes"))
        val files = LIBRARY.map { (name, text) -> Files.writeString(sources.resolve(name), text) }
        val compiler = ToolProvider.getSystemJavaCompiler()
        compiler.getStandardFileManager(null, null, null).use { manager ->
            val units = manager.getJavaFileObjectsFromPaths(files)
            assertTrue(compiler.getTask(null, manager, null, listOf("-d", classes.toString()), null, units).call())
        }
        archive(root.resolve("library.jar"), classes)
        archive(root.resolve("library-sources.jar"), root.resolve("sources"))
        return root
    }

    private fun archive(target: Path, directory: Path) {
        val files = Files.walk(directory).use { found -> found.filter(Files::isRegularFile).sorted().toList() }
        JarOutputStream(Files.newOutputStream(target)).use { output ->
            for (file in files) {
                output.putNextEntry(JarEntry(directory.relativize(file).joinToString("/")))
                Files.copy(file, output)
                output.closeEntry()
            }
        }
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target))
    }
}

private val LIBRARY =
    mapOf(
        "Door.java" to
            """
            package library;
            public class Door implements AutoCloseable, Iterable<String> {
                public int width;
                public Door(int size) {}
                public Door(String name) {}
                public static Door open(String name) { return new Door(name); }
                public static Door open(int size) { return new Door(size); }
                @Override public void close() {}
                @Override public java.util.Iterator<String> iterator() { return null; }
            }
            """
                .trimIndent(),
        "Left.java" to "package library;\npublic interface Left { void shared(); }\n",
        "Right.java" to "package library;\npublic interface Right { void shared(); }\n",
        "Joined.java" to "package library;\npublic interface Joined extends Left, Right {}\n",
    )

private val JAVA =
    """
    package consumer;
    import library.Door;
    import library.Joined;
    import static library.Door.open; /*import*/
    import static kotlin.collections.CollectionsKt.listOfNotNull; /*kotlin import*/
    public class Use {
        /** {@link Door#open} */ /*link*/
        Door imported() { return open("a"); /*static import*/ }
        Door qualified() { return Door.open("b"); /*qualified*/ }
        Door number() { return Door.open(1); /*number*/ }
        java.util.function.Function<String, Door> reference() { return Door::open; /*reference*/ }
        int width(Door door) { return door.width; /*field*/ }
        Door anonymous() { return new Door(1) {} /*anonymous*/; }
        Door made() { return new Door(2) /*new*/; }
        void closed(Door door) { try (door) {} }
        void each(Door door) { for (String item : door) {} }
        void merged(Joined joined) { joined.shared(); /*merged*/ }
        Object kotlin() { return kotlin.collections.CollectionsKt.listOfNotNull("a"); /*kotlin function*/ }
        int last(java.util.List<String> all) { return kotlin.collections.CollectionsKt.getLastIndex(all); }
        Object pair(kotlin.Pair<String, String> pair) { return pair.getFirst(); }
        static class Gate extends Door { Gate() { super(3) /*super*/; } }
    }
    """
        .trimIndent()
