package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * A constructor delegation call `this(...)` or `super(...)` calls a constructor through a keyword, not through the
 * class name. A complete constructor references read lists each such call, anchored to its keyword.
 */
class NativeConstructorDelegationReferenceTest : NativeReferenceFixtureTest() {
    override val fixtureSdkName = "constructor-delegation-reference-jdk"

    override fun runInDispatchThread() = false

    fun testReferencesOfAPrimaryConstructorIncludeThisDelegationCalls() {
        val source =
            "package proof\n" +
                "class Box(val n: Int) { constructor(s: String) : this(s.length) }\n" +
                "class Twin(val n: Int) { constructor(s: String) : this(s.length) }\n"
        val offsets = completeOffsets(source, constructorOf("Box"))
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("this(s.length)"))), offsets)
    }

    fun testReferencesOfAnEnumConstructorIncludeThisDelegationCalls() {
        val source =
            "package proof\n" +
                "enum class Box(val weight: Int) { light(1), plain; constructor() : this(0) }\n"
        val offsets = completeOffsets(source, constructorOf("Box"), ENUM_CALLER_SOURCE)
        assertEquals(listOf(target(source.indexOf("(1)")), target(source.indexOf("this(0)"))), offsets)
    }

    fun testReferencesOfASuperclassConstructorIncludeSuperDelegationCalls() {
        val source =
            "package proof\n" +
                "open class Box(val n: Int)\n" +
                "class Sub : Box { constructor() : super(1) }\n" +
                "open class Other(val n: Int)\n" +
                "class Peer : Other { constructor() : super(2) }\n"
        val offsets = completeOffsets(source, constructorOf("Box"))
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("super(1)"))), offsets)
    }

    fun testReferencesOfASecondaryConstructorIncludeThisDelegationCalls() {
        val source =
            "package proof\n" +
                "class Box(val n: Int) {\n" +
                "    constructor(s: String) : this(s.length)\n" +
                "    constructor(c: Char) : this(c.toString())\n" +
                "}\n"
        val offsets =
            completeOffsets(source, { file ->
                file.declarations.filterIsInstance<KtClass>().single().secondaryConstructors.first()
            })
        assertEquals(listOf(target(source.indexOf("this(c.toString())"))), offsets)
    }

    fun testCallersOfAPrimaryConstructorIncludeThisDelegationCalls() {
        val source =
            "package proof\n" + "class Box(val n: Int) { constructor(s: String) : this(s.length) }\n"
        val offsets = completeOffsets(source, constructorOf("Box"), meaning = RelationMeaning.Callers) { batch ->
                batch.facts.map { it.occurrence }
            }
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("this(s.length)"))), offsets)
    }

    /** Native reference search reads the `super(...)` call of a Java subclass. */
    fun testReferencesOfASuperclassConstructorIncludeJavaSuperCalls() {
        val source = "package proof\nopen class Box(val n: Int)\n"
        val caller = "package consumer;\npublic class Caller extends proof.Box { public Caller() { super(1); } }\n"
        val offsets = completeOffsets(source, constructorOf("Box"), caller, callerName = "Caller.java")
        assertEquals(listOf("Caller.java:${caller.indexOf("super(1)")}"), offsets)
    }

    /** An implicit `super()` call has no keyword to anchor, so the read names the omission. */
    fun testAnImplicitSuperCallQualifiesTheReferencesOfADefaultableConstructor() {
        val source = "package proof\nopen class Box(val n: Int = 0)\nclass Sub : Box { constructor() }\n"
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareReferenceFixture(source, CALLER_SOURCE, selectTarget = constructorOf("Box"))
        }
        val compilation = runBlocking { fixture.read(RelationMeaning.References) }
        assertTrue(
            "An unanchored implicit call must qualify the read, received $compilation",
            compilation is RelationCompilation.Qualified &&
                compilation.coverage.limitations == setOf(RelationLimitation.UNSUPPORTED_ITEM),
        )
    }

    /** A constructor that needs an argument cannot be selected by an implicit `super()` call. */
    fun testAnImplicitSuperCallLeavesTheReferencesOfAnotherConstructorComplete() {
        val source =
            "package proof\nopen class Box(val n: Int) { constructor() : this(0) }\nclass Sub : Box { constructor() }\n"
        val offsets = completeOffsets(source, constructorOf("Box"))
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("this(0)"))), offsets)
    }

    private fun constructorOf(name: String): (KtFile) -> KtNamedDeclaration = { file ->
        file.declarations.filterIsInstance<KtClass>().single { it.name == name }.primaryConstructor
            as KtNamedDeclaration
    }

    private fun target(offset: Int): String = "Target.kt:$offset"

    /**
     * The file name and start offset of each occurrence of a complete read, sorted: the reference occurrences of a
     * references read, or the fact occurrences of a callers read.
     */
    private fun completeOffsets(
        targetSource: String,
        select: (KtFile) -> KtNamedDeclaration,
        callerSource: String = CALLER_SOURCE,
        callerName: String = "Caller.kt",
        meaning: RelationMeaning = RelationMeaning.References,
        occurrences: (RelationBatch) -> List<RelationOccurrence> = { batch ->
            batch.referenceOccurrences.map { it.occurrence }
        },
    ): List<String> {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture = prepareNamedCallerFixture(targetSource, callerName, callerSource, select)
        }
        val compilation = runBlocking { fixture.read(meaning) }
        assertTrue(
            "Constructor $meaning must be complete, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        return occurrences((compilation as RelationCompilation.Complete).batch)
            .map { occurrence ->
                val name = if (occurrence.file.toString().contains(callerName)) callerName else "Target.kt"
                name to occurrence.range.startInclusive
            }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .map { (name, offset) -> "$name:$offset" }
    }
}

// The caller's only use is `Box` at offset 38.
private const val CALLER_SOURCE = "package consumer\nfun caller() = proof.Box(1)\n"
private const val CALLER_BOX = "Caller.kt:38"
private const val ENUM_CALLER_SOURCE = "package consumer\nfun caller(): Int = proof.Box.light.weight\n"
