package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import java.util.concurrent.atomic.AtomicInteger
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
            "package proof\n" + "enum class Box(val weight: Int) { light(1), plain; constructor() : this(0) }\n"
        val offsets = completeOffsets(source, constructorOf("Box"), ENUM_CALLER)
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
            completeOffsets(
                source,
                { file ->
                    file.declarations.filterIsInstance<KtClass>().single().secondaryConstructors.first()
                },
            )
        assertEquals(listOf(target(source.indexOf("this(c.toString())"))), offsets)
    }

    fun testCallersOfAPrimaryConstructorIncludeThisDelegationCalls() {
        val source = "package proof\n" + "class Box(val n: Int) { constructor(s: String) : this(s.length) }\n"
        val offsets = completeOffsets(source, constructorOf("Box"), kind = CALLERS)
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("this(s.length)"))), offsets)
    }

    /** Native reference search reads the `super(...)` call of a Java subclass. */
    fun testReferencesOfASuperclassConstructorIncludeJavaSuperCalls() {
        val source = "package proof\nopen class Box(val n: Int)\n"
        val caller =
            CallerFile(
                "Caller.java",
                "package consumer;\npublic class Caller extends proof.Box { public Caller() { super(1); } }\n",
            )
        val offsets = completeOffsets(source, constructorOf("Box"), caller)
        assertEquals(listOf("Caller.java:${caller.source.indexOf("super(1)")}"), offsets)
    }

    /** Kotlin adds the `super()` call, so the use is at the `constructor` keyword. */
    fun testReferencesOfADefaultableConstructorIncludeAnAddedSuperCall() {
        val source = "package proof\nopen class Box(val n: Int = 0)\nclass Sub : Box { constructor() }\n"
        val offsets = completeOffsets(source, constructorOf("Box"))
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("constructor()"))), offsets)
    }

    /** A constructor that needs an argument cannot be selected by an implicit `super()` call. */
    fun testAnImplicitSuperCallLeavesTheReferencesOfAnotherConstructorComplete() {
        val source =
            "package proof\nopen class Box(val n: Int) { constructor() : this(0) }\nclass Sub : Box { constructor() }\n"
        val offsets = completeOffsets(source, constructorOf("Box"))
        assertEquals(listOf(CALLER_BOX, target(source.indexOf("this(0)"))), offsets)
    }

    /**
     * A construction breaks with the constructor, so it is a use of the class. The type `Crate` names the alias only.
     */
    fun testReferencesOfAClassIncludeDelegationCallsAndConstructionsThroughATypealias() {
        val source =
            "package proof\n" +
                "open class Box(val n: Int) { constructor() : this(0) }\n" +
                "typealias Crate = Box\n" +
                "class Sub : Box { constructor() : super(1) }\n" +
                "fun crate(): Crate = Crate(2)\n"
        val offsets =
            completeOffsets(
                source,
                { file -> file.declarations.filterIsInstance<KtClass>().single { it.name == "Box" } },
            )
        assertEquals(
            listOf(CALLER_BOX) +
                listOf("this(0)", "Box\nclass Sub", "Box { constructor() : super", "super(1)", "Crate(2)").map {
                    target(source.indexOf(it))
                },
            offsets,
        )
    }

    /** Native search follows an import alias of a class, but not for the constructor that the alias calls. */
    fun testReferencesOfAConstructorIncludeItsCallsThroughAnImportAlias() {
        val source = "package proof\nopen class Box(val n: Int) { constructor(s: String) : this(s.length) }\n"
        val caller =
            CallerFile(
                "Caller.kt",
                "package consumer\nimport proof.Box as Crate\nclass Sub : Crate(1)\n" +
                    "fun made() = Crate(2)\nfun text() = Crate(\"3\")\nval made: (Int) -> Any = ::Crate\n",
            )
        val imported =
            listOf("Crate(1)", "Crate(2)").map { "Caller.kt:${caller.source.indexOf(it)}" } +
                "Caller.kt:${caller.source.indexOf("::Crate") + 2}"
        assertEquals(
            imported + target(source.indexOf("this(s.length)")),
            completeOffsets(source, constructorOf("Box"), caller),
        )
    }

    /** A type and a call of another class with the same short name must not use the capacity of the calls. */
    fun testOnlyConstructionsThroughAnImportAliasBecomeCandidates() {
        val types = (1..20).joinToString("\n") { "fun keep$it(crate: Crate): Crate = crate" }
        val others = (1..20).joinToString("\n") { "fun other$it() = Other($it)" }
        val caller =
            CallerFile(
                "Caller.kt",
                "package consumer\nimport proof.Box as Crate\nimport consumer.Outer.Box as Other\n" +
                    "class Outer { class Box(val n: Int) }\n$types\n$others\nfun made() = Crate(2)\n",
            )
        val candidates = AtomicInteger()
        val counts =
            object : IntellijReadObservation {
                override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
                    if (counter == IntellijReadCounter.RELATION_CANDIDATES) candidates.addAndGet(amount)
                }

                override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) = Unit
            }
        val compilation =
            read(
                targetSource = "package proof\nclass Box(val n: Int)\n",
                select = constructorOf("Box"),
                caller = caller,
                meaning = REFERENCES.meaning,
                observation = counts,
            )
        assertTrue("The read must be complete: $compilation", compilation is RelationCompilation.Complete)
        assertEquals(1, candidates.get())
    }

    /** The typealias expands to the class through the import alias, so its calls construct the class too. */
    fun testReferencesOfAConstructorIncludeItsCallsThroughATypealiasOfAnImportAlias() {
        val source = "package proof\nclass Box(val n: Int)\n"
        val caller =
            CallerFile(
                "Caller.kt",
                "package consumer\nimport proof.Box as Crate\ntypealias Later = Crate\nfun late() = Later(4)\n",
            )
        assertEquals(
            listOf("Caller.kt:${caller.source.indexOf("Later(4)")}"),
            completeOffsets(source, constructorOf("Box"), caller),
        )
    }

    private fun constructorOf(name: String): (KtFile) -> KtNamedDeclaration = { file ->
        file.declarations.filterIsInstance<KtClass>().single { it.name == name }.primaryConstructor
            as KtNamedDeclaration
    }

    private fun target(offset: Int): String = "Target.kt:$offset"

    private fun read(
        targetSource: String,
        select: (KtFile) -> KtNamedDeclaration,
        caller: CallerFile,
        meaning: RelationMeaning,
        observation: IntellijReadObservation = IntellijReadObservation.None,
    ): RelationCompilation {
        lateinit var fixture: NativeReferenceFixture
        ApplicationManager.getApplication().invokeAndWait {
            fixture =
                prepareNamedCallerFixture(
                    targetSource = targetSource,
                    callerName = caller.name,
                    callerSource = caller.source,
                    selectTarget = select,
                )
        }
        return runBlocking { fixture.read(meaning, observation) }
    }

    /** The file name and start offset of each occurrence of a complete read, sorted. */
    private fun completeOffsets(
        targetSource: String,
        select: (KtFile) -> KtNamedDeclaration,
        caller: CallerFile = KOTLIN_CALLER,
        kind: OccurrenceRead = REFERENCES,
    ): List<String> {
        val compilation = read(targetSource = targetSource, select = select, caller = caller, meaning = kind.meaning)
        assertTrue(
            "Constructor ${kind.meaning} must be complete, received $compilation",
            compilation is RelationCompilation.Complete,
        )
        return kind
            .occurrences((compilation as RelationCompilation.Complete).batch)
            .map { occurrence ->
                val name = if (occurrence.file.toString().contains(caller.name)) caller.name else "Target.kt"
                name to occurrence.range.startInclusive
            }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .map { (name, offset) -> "$name:$offset" }
    }
}

private class CallerFile(val name: String, val source: String)

/** A read meaning and the occurrences that its complete batch lists. */
private class OccurrenceRead(
    val meaning: RelationMeaning,
    val occurrences: (RelationBatch) -> List<RelationOccurrence>,
)

private val REFERENCES =
    OccurrenceRead(RelationMeaning.References) { batch -> batch.referenceOccurrences.map { it.occurrence } }
private val CALLERS = OccurrenceRead(RelationMeaning.Callers) { batch -> batch.facts.map { it.occurrence } }

// The caller's only use is `Box` at offset 38.
private val KOTLIN_CALLER = CallerFile("Caller.kt", "package consumer\nfun caller() = proof.Box(1)\n")
private const val CALLER_BOX = "Caller.kt:38"
private val ENUM_CALLER = CallerFile("Caller.kt", "package consumer\nfun caller(): Int = proof.Box.light.weight\n")
