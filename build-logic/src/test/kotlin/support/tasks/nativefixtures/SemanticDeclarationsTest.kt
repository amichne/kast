package support.tasks.nativefixtures

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

class SemanticDeclarationsTest {
    private val selected = listOf("*ExampleTest", "*PartialTest.testIncluded")
    private val header = "test_result_id\tverification_owner"
    private val rows = listOf(
        header,
        "one.ExampleTest#testNew\t:one",
        "two.ExampleTest#testElsewhere\t:two",
        "one.PartialTest#testIncluded\t:one",
    )

    private fun fixtures() = sequenceOf(fixture("one/ExampleTest", "testNew"), fixture("one/PartialTest", "testIncluded", "testOther"))

    @Test
    fun `compiled fixture methods match each owner's class and method filters without starting an IDE`() {
        assertEquals(emptyList<String>(), declarationIssues(":one", selected, rows, fixtures()))
    }

    @Test
    fun `both sides of a rename are reported even when the count is unchanged`() {
        val retired = rows.map { it.replace("testNew", "testRetired") }
        assertEquals(
            listOf("Missing declaration one.ExampleTest#testRetired", "Unlisted declaration one.ExampleTest#testNew"),
            declarationIssues(":one", selected, retired, fixtures()),
        )
    }

    @Test
    fun `the gate rejects an empty owner a repeated identity and an ambiguous filter`() {
        assertThrows(IllegalArgumentException::class.java) { val _ = declarationIssues(":other", selected, rows, fixtures()) }
        assertThrows(IllegalArgumentException::class.java) { val _ = declarationIssues(":one", selected, rows + rows.last(), fixtures()) }
        assertThrows(IllegalArgumentException::class.java) { val _ = declarationIssues(":one", listOf("*Test.*"), rows, fixtures()) }
    }

    @Test
    fun `an extra method in a selected class is visible`() {
        val classes = sequenceOf(fixture("one/ExampleTest", "testNew", "testAdded"), fixture("one/PartialTest", "testIncluded"))
        assertEquals(listOf("Unlisted declaration one.ExampleTest#testAdded"), declarationIssues(":one", selected, rows, classes))
    }

    private fun fixture(name: String, vararg testNames: String): ByteArray =
        ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "junit/framework/TestCase", null)
            for (test in testNames) visitMethod(Opcodes.ACC_PUBLIC, test, "()V", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PRIVATE, "testPrivate", "()V", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "testStatic", "()V", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC, "testWithInput", "(I)V", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC, "helper", "()V", null, null).visitEnd()
            visitEnd()
        }.toByteArray()
}
