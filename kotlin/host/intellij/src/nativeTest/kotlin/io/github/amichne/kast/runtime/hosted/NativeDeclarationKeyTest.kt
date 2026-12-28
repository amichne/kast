package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import kotlinx.coroutines.runBlocking

/** The compiler gives a source declaration one key in each checkout, and the key alone finds the declaration again. */
internal class NativeDeclarationKeyTest : NativeDeclarationKeyCase() {
    fun testOneKeySelectsTheSameDeclarationInTwoCheckouts() = runBlocking {
        val sdk = sdk()
        val first = checkout("first", sdk, SOURCES)
        val keys = first.rows(run(everything)).mapNotNull { it.key as? QuerySymbolKeyDocument.Available }
        assertEquals(EXPECTED_KEYS, keys.map(::text).toSet())
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.writeCommandAction(project).run<RuntimeException> {
                checkNotNull(getOrCreateProjectBaseDir().findChild("first")).delete(this)
            }
        }
        val second = checkout("second", sdk, MOVED_SOURCES)
        for (key in EXPECTED_KEYS) {
            val row = second.rows(run(source(key))).single()
            assertEquals(key, text(checkNotNull(row.key)))
        }
    }

    fun testAnAbsentKeyNamesTheOverloadsThatExist() = runBlocking {
        val rejection = checkout("only", sdk(), SOURCES).rejection(source("v1:function:demo.total:(kotlin.Long)"))
        assertEquals(DeclarationKeyRejectionReason.NOT_FOUND, rejection.reason)
        assertEquals(
            setOf("v1:function:demo.total:(kotlin.Int)", "v1:function:demo.total:(kotlin.String)"),
            rejection.candidates.values.map { it.key.value }.toSet(),
        )
    }

    fun testAnAbsentConstructorNamesTheConstructorsThatExist() = runBlocking {
        val rejection = checkout("only", sdk(), SOURCES).rejection(source("v1:constructor:demo.Order:(kotlin.Long)"))
        assertEquals(DeclarationKeyRejectionReason.NOT_FOUND, rejection.reason)
        assertEquals(
            setOf("v1:constructor:demo.Order:(kotlin.String)", "v1:constructor:demo.Order:()"),
            rejection.candidates.values.map { it.key.value }.toSet(),
        )
    }

    fun testASharedKeyNeedsAScope() = runBlocking {
        val hidden = "package demo\nprivate fun hidden() = 1\n"
        val fixture = checkout("only", sdk(), mapOf("demo/a/A.kt" to hidden, "demo/b/B.kt" to hidden))
        val key = "v1:function:demo.hidden:()"
        val rejection = fixture.rejection(source(key))
        assertEquals(DeclarationKeyRejectionReason.AMBIGUOUS, rejection.reason)
        assertEquals(listOf(key, key), rejection.candidates.values.map { it.key.value })
        val files = rejection.candidates.values.map { it.file.value.substringAfterLast('/') }.toSet()
        assertEquals(setOf("A.kt", "B.kt"), files)
        assertEquals(1, fixture.rows(run(source(key, "src/demo/b"))).size)
    }

    fun testADeclarationWithoutAKeySaysSo() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        val local = fixture.rows(run(named("step", QueryLocalDeclarationsDocument.INCLUDE))).single()
        assertEquals(QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.LOCAL_DECLARATION), local.key)
        val compiled =
            QueryFromDocument.Library(packetQueryText("listOfNotNull"), packetQueryText("kotlin.collections"))
        val library = fixture.rows(run(compiled))
        assertEquals(
            setOf(QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.LIBRARY_DECLARATION)),
            library.map { it.key }.toSet(),
        )
    }
}

private val SOURCES =
    mapOf(
        "demo/Orders.kt" to
            """
            package demo
            class Order(val id: String) {
                constructor() : this("none")
                fun add(line: String) = Unit
            }
            enum class State { OPEN }
            typealias Id = String
            val String.width: Int get() = length
            fun total(count: Int): Int {
                fun step() = count
                return step()
            }
            fun total(text: String) = text.length
            fun <T> List<T>.pick(block: (T) -> Boolean): T = first(block)
            fun later(block: suspend (index: Int, Id?) -> Unit) = block
            """
                .trimIndent()
    )

/** The same declarations in another order, at other offsets and in other files of the package. */
private val MOVED_SOURCES =
    mapOf(
        "demo/moved/Totals.kt" to
            """
            package demo
            // The compiler identity of a declaration has no position.
            fun <T> List<T>.pick(block: (T) -> Boolean): T = first(block)
            fun later(block: suspend (index: Int, Id?) -> Unit) = block
            fun total(text: String) = text.length
            fun total(count: Int): Int = count
            typealias Id = String
            """
                .trimIndent(),
        "demo/Orders.kt" to
            """
            package demo
            val String.width: Int get() = length
            enum class State { CLOSED, OPEN }
            class Order(val id: String) {
                fun other() = Unit
                fun add(line: String) = Unit
                constructor() : this("none")
            }
            """
                .trimIndent(),
    )

private val EXPECTED_KEYS =
    setOf(
        "v1:class:demo.Order",
        "v1:constructor:demo.Order:(kotlin.String)",
        "v1:constructor:demo.Order:()",
        "v1:property:demo.Order.id",
        "v1:function:demo.Order.add:(kotlin.String)",
        "v1:class:demo.State",
        "v1:enum_entry:demo.State.OPEN",
        "v1:type_alias:demo.Id",
        "v1:property:demo.width:[kotlin.String]",
        "v1:function:demo.total:(kotlin.Int)",
        "v1:function:demo.total:(kotlin.String)",
        "v1:function:demo.later:(kotlin.coroutines.SuspendFunction2<kotlin.Int,kotlin.String?,kotlin.Unit>)",
        "v1:function:demo.pick:<T>[kotlin.collections.List<T>](kotlin.Function1<T,kotlin.Boolean>)",
    )
