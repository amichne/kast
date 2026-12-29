package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlinx.coroutines.runBlocking
import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.Opcodes

/** The key of a Java library function with type parameters has the types of the descriptor in its class file. */
internal class NativeLibraryTypeBoundKeyTest : NativeDeclarationKeyCase() {
    /**
     * A module can compile against a library without a dependency of it. The bound of a type parameter then has no
     * class file, but the class file of the library states its name, as the descriptor of the method does.
     */
    fun testAKeyNamesATypeBoundThatNoLibraryDeclares() = runBlocking {
        val methods =
            mapOf(
                "bound" to Pair("<T:Ldep/Type;>(TT;)V", "dep.Type"),
                "array" to Pair("<T:Ldep/Type;>([TT;)V", "dep.Type[]"),
                "chain" to Pair("<T:Ldep/Type;U:TT;>(TU;)V", "dep.Type"),
                "generic" to Pair("<T:Ldep/Box<Ljava/lang/String;>;>(TT;)V", "dep.Box"),
                "contract" to Pair("<T::Ldep/Type;>(TT;)V", "dep.Type"),
                "mixed" to Pair("<T:Ljava/lang/Object;:Ldep/Type;>(TT;)V", "java.lang.Object"),
                "free" to Pair("<T:Ljava/lang/Object;>(TT;)V", "java.lang.Object"),
                "known" to Pair("<T:Ljava/lang/Number;:Ldep/Type;>(TT;)V", "java.lang.Number"),
            )
        val archive = Files.createTempDirectory("library-key").resolve("without-dependency.jar")
        JarOutputStream(Files.newOutputStream(archive)).use { jar ->
            jar.putNextEntry(JarEntry("lib/Bounds.class"))
            jar.write(genericFile("lib/Bounds", methods.mapValues { it.value.first }))
            jar.closeEntry()
        }
        ApplicationManager.getApplication().invokeAndWait {
            val url = "jar://$archive!/"
            ModuleRootModificationUtil.addModuleLibrary(module, url, listOf(url), emptyList())
        }
        val calls = "package demo\nfun call() {\n    lib.Bounds.bound(null)\n    lib.Bounds.free(null)\n}"
        val fixture = checkout("only", sdk(), mapOf("demo/Bound.kt" to calls))
        val keys = methods.mapValues { (name, method) -> "v1:library:java_method:lib.Bounds.$name:(${method.second})" }

        for ((name, key) in keys) {
            val rows = fixture.rows(run(QueryFromDocument.Library(packetQueryText(name), packetQueryText("lib"))))
            assertEquals(listOf(key), rows.map { text(checkNotNull(it.key)) })
        }
        for (name in listOf("bound", "free")) assertEquals(listOf("Bound.kt"), fixture.references(keys.getValue(name)))
    }

    /** The class file of static methods with one parameter. [signatures] gives the generic signature of each method. */
    private fun genericFile(owner: String, signatures: Map<String, String>): ByteArray {
        val type = ClassWriter(0)
        type.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null)
        for ((name, signature) in signatures) {
            // Only the signature gives IntelliJ the type parameters. The name of the bound in it is also the
            // descriptor.
            val bound = signature.substringAfter(':').trimStart(':').substringBefore(';').substringBefore('<')
            val array = if ("([" in signature) "[" else ""
            val access = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_NATIVE
            type.visitMethod(access, name, "($array$bound;)V", signature, null).visitEnd()
        }
        type.visitEnd()
        return type.toByteArray()
    }
}
