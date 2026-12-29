package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.UseScopeEnlarger
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.relation.intellij.LibraryDirectoryUseScope
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlinx.coroutines.runBlocking
import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.Opcodes

/** The key of a JDK or library function leads to its declaration in the class file, and from there to each use. */
internal class NativeLibraryDeclarationKeyTest : NativeDeclarationKeyCase() {
    fun testAKeyFindsItsFunctionAndEachUse() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)

        for ((key, files) in USES) {
            assertEquals(key, text(checkNotNull(fixture.rows(run(source(key))).single().key)))
            assertEquals(key, files, fixture.references(key))
        }
    }

    fun testASearchOfALibraryPrintsTheKeyOfEachFunction() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        val listOfNotNull = "v1:library:function:kotlin.collections.listOfNotNull:<T:kotlin.Any>"

        for ((name, owner, keys) in
            listOf(
                Triple(
                    "of",
                    "java.nio.file",
                    setOf(PATH_OF, "v1:library:java_method:java.nio.file.Path.of:(java.net.URI)"),
                ),
                Triple("listOfNotNull", "kotlin.collections", setOf("$listOfNotNull(T?)", "$listOfNotNull(vararg T?)")),
            )) {
            val rows = fixture.rows(run(QueryFromDocument.Library(packetQueryText(name), packetQueryText(owner))))
            assertEquals(keys, rows.map { text(checkNotNull(it.key)) }.toSet())
            for (row in rows) {
                val key = text(checkNotNull(row.key))
                assertEquals(key, row.symbolId, fixture.rows(run(source(key))).single().symbolId)
            }
        }
    }

    /** Two versions of a library, or two JDKs, declare one function twice, and a call binds to one of them. */
    fun testAKeyMeansEachCopyOfItsFunction() = runBlocking {
        val sdk = sdk()
        val copy = Files.createTempDirectory("library-key").resolve("copied-stdlib.jar")
        Files.copy(Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar"), copy)
        addLibrary(copy)
        val fixture = checkout("only", sdk, SOURCES)
        val key = "v1:library:function:kotlin.text.Regex.matches:(kotlin.CharSequence)"

        val archives = fixture.rows(run(source(key))).map { it.location?.file?.value?.substringBefore("!/") }
        assertEquals(archives.toString(), 2, archives.distinct().size)
        assertEquals(listOf("Use.kt"), fixture.references(key))
    }

    /** A library that changed from Java to Kotlin: a call binds to a function that a key of the other kind names. */
    fun testAFunctionInTwoLanguagesHasNoCompleteAnswer() = runBlocking {
        val sdk = sdk()
        val olderVersion = Files.createTempDirectory("library-key").resolve("older-version.jar")
        JarOutputStream(Files.newOutputStream(olderVersion)).use { jar ->
            jar.write(owner = "kotlin/text/Regex", method = "matches", descriptor = "(Ljava/lang/CharSequence;)Z")
            jar.write(owner = "kotlin/io/ConsoleKt", method = "println", descriptor = "(Ljava/lang/Object;)V")
            // The class file has the name `isNegative-impl`, and a static method of Java is one of the companion.
            jar.write(owner = "kotlin/time/Duration", method = "isNegative", descriptor = "()Z")
            jar.write(owner = "kotlin/uuid/Uuid", method = "parse", descriptor = "(Ljava/lang/String;)V")
        }
        addLibrary(olderVersion)
        val fixture = checkout("only", sdk, SOURCES)

        for (key in
            listOf(
                "v1:library:function:kotlin.text.Regex.matches:(kotlin.CharSequence)",
                "v1:library:java_method:kotlin.text.Regex.matches:(java.lang.CharSequence)",
                "v1:library:function:kotlin.io.println:(kotlin.Any?)",
                "v1:library:java_method:kotlin.io.ConsoleKt.println:(java.lang.Object)",
                "v1:library:function:kotlin.time.Duration.isNegative:()",
                "v1:library:function:kotlin.uuid.Uuid.Companion.parse:(kotlin.String)",
                "v1:library:java_method:kotlin.uuid.Uuid.parse:(java.lang.String)",
            )) assertEquals(
            key,
            DeclarationKeyRejectionReason.SEARCH_INCOMPLETE,
            fixture.rejection(source(key)).reason,
        )
    }

    /** A repository can hold the source of a library beside a module that uses a published version. */
    fun testSourceInAnotherLanguageIsNoCopyOfTheLibrary() = runBlocking {
        val sdk = sdk()
        val published = Files.createTempDirectory("library-key").resolve("published.jar")
        JarOutputStream(Files.newOutputStream(published)).use { it.write("acme/Tool", "run", "()V") }
        addLibrary(published)
        val tool = "package acme\nclass Tool { fun run() {} }\n"
        val fixture = checkout("only", sdk, SOURCES + ("acme/Tool.kt" to tool))

        assertEquals(1, fixture.rows(run(source("v1:library:java_method:acme.Tool.run:()"))).size)
    }

    /** A build can commit an archive, and the metadata of a multiplatform library is below the root too. */
    fun testAnArchiveBelowTheWorkspaceRootIsALibrary() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        val root = Path.of(checkNotNull(project.basePath)).resolve("only")
        val archive = Files.createDirectory(root.resolve("libs")).resolve("acme.jar")
        JarOutputStream(Files.newOutputStream(archive)).use { it.write("acme/Tool", "run", "()V") }
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(archive))
        addLibrary(archive)
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        assertEquals(1, fixture.rows(run(source("v1:library:java_method:acme.Tool.run:()"))).size)
    }

    /** A build can use class files that no archive holds, and another module can have their directory. */
    fun testAClassDirectoryBelowTheWorkspaceRootIsALibrary() = runBlocking {
        ExtensionTestUtil.addExtensions(
            UseScopeEnlarger.EP_NAME,
            listOf(LibraryDirectoryUseScope()),
            testRootDisposable,
        )
        val use =
            """
            package demo;
            class Tools {
                void run(acme.Tool tool) { tool.run(); }
                void close(acme.Tool tool) { try (acme.Tool open = tool) {} }
                boolean match(Object value) { return value instanceof acme.Size(int width); }
            }
            """
        val fixture = checkout("only", sdk(), SOURCES + ("demo/Tools.java" to use.trimIndent()))
        val classes = Path.of(checkNotNull(project.basePath)).resolve("only/classes")
        val tool = Files.createDirectories(classes.resolve("acme")).resolve("Tool.class")
        val methods = mapOf("run" to "()V", "close" to "()V")
        Files.write(tool, classFile("acme/Tool", methods, listOf("java/lang/AutoCloseable")))
        val size = tool.resolveSibling("Size.class")
        Files.write(size, recordFile(owner = "acme/Size", component = "width"))
        listOf(tool, size).forEach { checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it)) }
        addLibraryRoot("file://$classes")
        ModuleRootModificationUtil.addContentRoot(createModule("holder"), classes.toString())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val key = "v1:library:java_method:acme.Tool.run:()"

        val named = fixture.rows(run(QueryFromDocument.Library(packetQueryText("run"), packetQueryText("acme"))))
        assertEquals(listOf(key), named.map { text(checkNotNull(it.key)) })
        assertEquals(named.map { it.symbolId }, fixture.rows(run(source(key))).map { it.symbolId })
        // No name stands at the calls of `close` and `width`, so the search reads each file that can hold one.
        val keys = listOf("Tool.run", "Tool.close", "Size.width").map { "v1:library:java_method:acme.$it:()" }
        assertEquals(keys.associateWith { listOf("Tools.java") }, keys.associateWith { fixture.references(it) })
    }

    /** A key does not state where its package ends, and here it seems to be `Utility`. No other package can use it. */
    fun testAFunctionOfAClassWithoutAPackageHasNoCompleteAnswer() = runBlocking {
        val sdk = sdk()
        val archive = Files.createTempDirectory("library-key").resolve("no-package.jar")
        JarOutputStream(Files.newOutputStream(archive)).use { it.write("Utility", "run", "()V") }
        addLibrary(archive)
        val fixture = checkout("only", sdk, SOURCES)

        val rejection = fixture.rejection(source("v1:library:java_method:Utility.run:()"))

        assertEquals(DeclarationKeyRejectionReason.SEARCH_INCOMPLETE, rejection.reason)
    }

    /** In Kotlin, `size()` of a Java collection is the property `size`, so no key of a function names it. */
    fun testAJavaFunctionWithAnotherNameInKotlinHasNoKey() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)

        for (key in
            listOf(
                "v1:library:java_method:java.util.ArrayList.size:()",
                "v1:library:java_method:java.util.ArrayList.remove:(int)",
                "v1:library:java_method:java.util.HashMap.keySet:()",
                "v1:library:java_method:java.math.BigDecimal.intValue:()",
            )) assertEquals(
            key,
            DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY,
            fixture.rejection(source(key)).reason,
        )
    }

    /** `remove(int)` is the overload without a key. The class file says that it is another function. */
    fun testAKeyStandsWhenOnlyAnotherOverloadHasNone() = runBlocking {
        val kotlin =
            """
            package demo
            fun remove(names: java.util.ArrayList<String>, sizes: java.util.ArrayList<Int>, last: java.util.LinkedList<Int>) {
                names.remove("a")
                sizes.remove(1)
                sizes.removeAt(0)
                last.remove(1)
                last.removeAt(0)
            }
            """
        val java =
            """
            package demo;
            class Removal {
                void remove(java.util.ArrayList<Integer> sizes) {
                    sizes.remove(Integer.valueOf(1));
                    sizes.remove(0);
                }
            }
            """
        val sources = mapOf("demo/Remove.kt" to kotlin.trimIndent(), "demo/Removal.java" to java.trimIndent())
        val fixture = checkout("only", sdk(), SOURCES + sources)

        assertEquals(
            mapOf(
                "v1:library:java_method:java.util.ArrayList.remove:(java.lang.Object)" to
                    listOf("Removal.java", "Remove.kt", "Remove.kt"),
                "v1:library:java_method:java.util.LinkedList.remove:(java.lang.Object)" to listOf("Remove.kt"),
            ),
            listOf("ArrayList", "LinkedList")
                .map { "v1:library:java_method:java.util.$it.remove:(java.lang.Object)" }
                .associateWith { fixture.references(it) },
        )
    }

    private fun addLibrary(archive: Path) = addLibraryRoot("jar://$archive!/")

    private fun addLibraryRoot(url: String) =
        ApplicationManager.getApplication().invokeAndWait {
            ModuleRootModificationUtil.addModuleLibrary(module, url, listOf(url), emptyList())
        }

    private fun JarOutputStream.write(owner: String, method: String, descriptor: String) {
        putNextEntry(JarEntry("$owner.class"))
        write(classFile(owner, mapOf(method to descriptor)))
        closeEntry()
    }

    /** The class file of a Java record with one `int`. */
    private fun recordFile(owner: String, component: String): ByteArray {
        val type = ClassWriter(0)
        type.visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_RECORD, owner, null, "java/lang/Record", null)
        type.visitRecordComponent(component, "I", null).visitEnd()
        type.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_NATIVE, component, "()I", null, null).visitEnd()
        type.visitEnd()
        return type.toByteArray()
    }

    /** The class file of an abstract Java class. [methods] gives the descriptor of each abstract method. */
    private fun classFile(
        owner: String,
        methods: Map<String, String>,
        interfaces: List<String> = emptyList(),
    ): ByteArray {
        val access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT
        val type = ClassWriter(0)
        type.visit(Opcodes.V17, access, owner, null, "java/lang/Object", interfaces.toTypedArray())
        methods.forEach { (method, descriptor) -> type.visitMethod(access, method, descriptor, null, null).visitEnd() }
        type.visitEnd()
        return type.toByteArray()
    }

    fun testAnAbsentLibraryKeyNamesTheOverloadsThatExist() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        val expected =
            mapOf(
                "v1:library:java_method:java.nio.file.Path.of:(java.lang.String)" to
                    setOf(
                        "v1:library:java_method:java.nio.file.Path.of:(java.lang.String,java.lang.String[])",
                        "v1:library:java_method:java.nio.file.Path.of:(java.net.URI)",
                    ),
                "v1:library:function:kotlin.collections.listOfNotNull:()" to
                    setOf(
                        "v1:library:function:kotlin.collections.listOfNotNull:<T:kotlin.Any>(T?)",
                        "v1:library:function:kotlin.collections.listOfNotNull:<T:kotlin.Any>(vararg T?)",
                    ),
                // Another kind of library declaration, a class that no library has, and a function of the source.
                "v1:library:function:java.nio.file.Path.of:(kotlin.String)" to emptySet(),
                "v1:library:java_method:java.nio.file.Missing.of:()" to emptySet(),
                "v1:library:function:demo.use:()" to emptySet(),
            )

        for ((key, candidates) in expected) {
            val rejection = fixture.rejection(source(key))
            assertEquals(key, DeclarationKeyRejectionReason.NOT_FOUND, rejection.reason)
            assertEquals(key, candidates, rejection.candidates.values.map { it.key.value }.toSet())
        }
    }

    fun testALibraryKeyAdmitsNoSourceScope() = runBlocking {
        val rejection = checkout("only", sdk(), SOURCES).rejection(source(PATH_OF, "src"))

        assertEquals(DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES, rejection.reason)
    }

    fun testOnlyAFunctionOfALibraryHasAKey() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        val absent = QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.LIBRARY_DECLARATION)

        for ((name, owner) in listOf("Path" to "java.nio.file", "Regex" to "kotlin.text", "indices" to "kotlin.text")) {
            val rows = fixture.rows(run(QueryFromDocument.Library(packetQueryText(name), packetQueryText(owner))))
            assertEquals(name, setOf(absent), rows.map { it.key }.toSet())
        }
    }

    private fun related(kind: RelationKindDocument) =
        QueryStepDocument.Related(kind, QueryExpansionScopeDocument.Workspace)

    /** The file of each reference to each copy of the function, in a complete answer. */
    private suspend fun NativeScopedTraceFixture.references(key: String): List<String> {
        val question =
            run(source(key), related(RelationKindDocument.REFERENCES)).copy(output = QueryOutputDocument.Occurrences)
        return when (val answer = answer(question)) {
            is OperationOutcome.Complete ->
                answer.evidence.payload.items.values
                    .map { checkNotNull(it as? QueryResultItemDocument.ReferenceOccurrence) }
                    .map { it.occurrence.occurrence.file.value }
                    .map { it.substringAfterLast('/') }
                    .sorted()
            is OperationOutcome.Qualified -> error("$key: ${answer.qualification}")
            is OperationOutcome.Rejected -> error("$key: ${answer.reason}")
        }
    }
}

private const val PATH_OF = "v1:library:java_method:java.nio.file.Path.of:(java.lang.String,java.lang.String[])"

private val SOURCES =
    mapOf(
        "demo/Use.kt" to
            """
            package demo
            import java.nio.file.Path
            fun use(regex: Regex, thread: Thread) {
                Path.of("a", "b")
                println("text")
                regex.matches("text")
                thread.start()
                listOf(1, 2).joinToString()
                java.util.Objects.requireNonNull(regex)
            }
            """
                .trimIndent(),
        "demo/Other.java" to
            """
            package demo;
            class Other {
                void use(Thread thread) {
                    java.nio.file.Path.of("a");
                    thread.start();
                    java.util.Objects.requireNonNull(thread);
                }
            }
            """
                .trimIndent(),
    )

private val USES =
    mapOf(
        PATH_OF to listOf("Other.java", "Use.kt"),
        "v1:library:java_method:java.lang.Thread.start:()" to listOf("Other.java", "Use.kt"),
        "v1:library:java_method:java.util.Objects.requireNonNull:(java.lang.Object)" to listOf("Other.java", "Use.kt"),
        "v1:library:function:kotlin.io.println:(kotlin.Any?)" to listOf("Use.kt"),
        "v1:library:function:kotlin.text.Regex.matches:(kotlin.CharSequence)" to listOf("Use.kt"),
        "v1:library:function:kotlin.collections.listOf:<T>(vararg T)" to listOf("Use.kt"),
        "v1:library:function:kotlin.collections.joinToString:<T>[kotlin.collections.Iterable<T>](" +
            "kotlin.CharSequence,kotlin.CharSequence,kotlin.CharSequence,kotlin.Int,kotlin.CharSequence," +
            "kotlin.Function1<T,kotlin.CharSequence>?)" to listOf("Use.kt"),
    )
