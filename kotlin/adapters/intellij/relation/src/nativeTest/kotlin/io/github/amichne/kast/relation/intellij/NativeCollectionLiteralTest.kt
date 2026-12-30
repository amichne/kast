package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning

/** With `-Xcollection-literals`, `val bag: Bag = [1, 2]` calls `Bag.of`. No name stands at the call. */
class NativeCollectionLiteralTest : NativeConventionFixture() {
    override val fixtureSdkName = "collection-literal-jdk"

    fun testALiteralIsACallOfTheFunctionThatK2Selects() {
        val fixture = literalFixture()
        for (meaning in listOf(RelationMeaning.References, RelationMeaning.Callers)) {
            assertEquals(
                mapOf(
                    "Bag.Companion.of" to listOf("argument", "literal", "named", "nested"),
                    "Tray.Companion.of" to listOf("nested", "tray"),
                    "Plain.Companion.of" to listOf("plain"),
                ),
                listOf("Bag.Companion.of", "Tray.Companion.of", "Plain.Companion.of").associateWith { name ->
                    fixture.complete(name, meaning).facts.map { it.source.name.value }.distinct().sorted()
                },
            )
        }
    }

    fun testCalleesContainTheFunctionThatALiteralCalls() {
        val fixture = literalFixture()
        for ((name, callees) in
            mapOf(
                "literal" to listOf("of"),
                "argument" to listOf("of", "take"),
                "array" to emptyList(),
                // The literal of an annotation is a constant, so only the annotation constructor remains.
                "annotated" to listOf("Marks"),
            )) {
            val facts = fixture.complete(name, RelationMeaning.Callees).facts
            assertEquals(name, callees, facts.map { it.target.name.value }.sorted())
        }
    }

    /** A literal without a known expected type can call any `of`. */
    fun testAnUnresolvedLiteralKeepsTheAnswerIncomplete() {
        val fixture = literalFixture("\nfun unknown(): Unknown = [1, 2]\n")
        val read = fixture.relation("Bag.Companion.of", RelationMeaning.References)
        assertTrue("Expected an incomplete read, received $read", read is RelationCompilation.Qualified)
    }

    private fun literalFixture(more: String = ""): NativeReferenceFixture {
        module.compileWith { collectionLiterals = true }
        return conventionFixture(SOURCE + more)
    }
}

private val SOURCE =
    """
    package consumer
    class Bag { companion object { operator fun of(vararg items: Int): Bag = Bag() } }
    class Tray { companion object { operator fun of(vararg bags: Bag): Tray = Tray() } }
    class Plain { companion object { fun of(vararg items: Int): Plain = Plain() } }
    annotation class Marks(val values: IntArray = [1, 2])
    fun take(bag: Bag) = bag
    fun literal(): Bag = [1, 2]
    fun named() = Bag.of(3)
    fun argument() = take([4])
    fun tray(): Tray = []
    fun nested(): Tray = [[1], [2]]
    fun plain() = Plain.of(5)
    fun array(): IntArray = [6]
    @Marks([7]) fun annotated() = 1
    """
        .trimIndent()
