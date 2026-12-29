package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DirectCallTarget
import io.github.amichne.kast.protocol.contract.KotlinMappedType
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.CALL
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.FUNCTION_VALUE
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.MENTION
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap.mapJavaToKotlin
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap.mapKotlinToJava
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap.mutabilityMappings
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.FqNameUnsafe

/** The query of a rule whose target is a function of the JDK or of a Kotlin library. */
internal class NativeLibraryCallRuleTest : NativeDeclarationKeyCase() {
    /** A form that the answer leaves out would turn a violation into a proof. */
    fun testACompleteAnswerHasEachFormOfACall() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)

        for ((key, uses) in USES) assertEquals(key, uses, fixture.uses(key))
    }

    fun testAFunctionThatNothingCallsHasACompleteAnswerWithoutRows() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)

        for (key in UNUSED) assertEquals(key, emptyList<Any>(), fixture.uses(key))
    }

    /** The compiler owns this list, so a new Kotlin version that maps one more type must fail here. */
    fun testEachTypeWithAKotlinNameAndAJavaNameIsKnown() = runBlocking {
        val fixture = checkout("only", sdk(), SOURCES)
        assertEquals(1, fixture.rows(run(source(UNUSED.first()))).size)
        val java = runReadAction { PACKAGES.flatMap(::classes) }.toSet()
        val toKotlin = java.mapNotNull { name -> mapJavaToKotlin(FqName(name))?.let { name to it.asFqNameString() } }
        // The compiler keeps the Java name of some types, such as `AtomicInteger`, so only this direction has them.
        val kotlin = runReadAction { KotlinFullClassNameIndex.getAllKeys(project) }.filter { it.startsWith("kotlin.") }
        val toJava = kotlin.mapNotNull { name ->
            mapKotlinToJava(FqNameUnsafe(name))?.let { it.asFqNameString() to name }
        }
        val mutable = mutabilityMappings.flatMap {
            listOf(it.kotlinReadOnly, it.kotlinMutable).map(ClassId::asFqNameString)
        }
        val pairs = toKotlin + toJava

        assertTrue("$pairs", ("java.util.List" to "kotlin.collections.List") in toKotlin)
        assertTrue("$pairs", ("java.util.concurrent.atomic.AtomicInteger" to "$ATOMICS.AtomicInt") in toJava)
        // The compiler gives this Java type no single Kotlin name, because it stands for each larger function type.
        val largeFunction = "kotlin.jvm.functions.FunctionN"
        val mapped = pairs.map { it.first }.toSet() + largeFunction
        assertEquals(mapped, (java + mapped).filter(KotlinMappedType::contains).toSet())
        assertEquals(emptyList<String>(), (pairs.map { it.second } + mutable).filterNot(KotlinMappedType::contains))
    }

    private fun classes(name: String): List<String> {
        val scope = GlobalSearchScope.allScope(project)
        val root = checkNotNull(JavaPsiFacade.getInstance(project).findPackage(name)) { name }
        return root.getClasses(scope).flatMap(::withNested).mapNotNull(PsiClass::getQualifiedName)
    }

    private fun withNested(type: PsiClass): List<PsiClass> = listOf(type) + type.innerClasses.flatMap(::withNested)

    /** Each use in a complete answer, in the order of the source. The target passes the check of a rule file first. */
    private suspend fun NativeScopedTraceFixture.uses(key: String): List<Pair<Int, RelationReferenceUsageDocument>> {
        assertTrue(key, DirectCallTarget.parse(key) is Refinement.Refined)
        val question =
            run(source(key), QueryStepDocument.Related(RelationKindDocument.REFERENCES, RULE_SCOPE))
                .copy(
                    output = QueryOutputDocument.Occurrences,
                    acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL,
                )
        return when (val answer = answer(question)) {
            is OperationOutcome.Complete ->
                answer.evidence.payload.items.values
                    .map { checkNotNull(it as? QueryResultItemDocument.ReferenceOccurrence).occurrence }
                    .map { it.occurrence.file.value.substringAfterLast('/') to it }
                    .sortedWith(compareBy({ it.first }, { it.second.occurrence.range.startInclusive.value }))
                    .map { (file, use) -> line(file, use.occurrence.range.startInclusive.value) to use.usage }
            is OperationOutcome.Qualified -> error("$key: ${answer.qualification}")
            is OperationOutcome.Rejected -> error("$key: ${answer.reason}")
        }
    }

    /** The number at the end of the line, which names the call in [USES]. */
    private fun line(file: String, offset: Int): Int {
        val source = SOURCES.getValue("demo/$file")
        return source.drop(offset).substringBefore('\n').substringAfterLast("// ").toInt()
    }
}

private const val ATOMICS = "kotlin.concurrent.atomics"

private val PACKAGES =
    listOf("java.lang", "java.lang.annotation", "java.util", "java.util.function", "java.util.concurrent.atomic") +
        listOf("kotlin", "kotlin.jvm.functions", "kotlin.jvm.internal")

private val RULE_SCOPE =
    QueryExpansionScopeDocument.Sources(
        sourceSets = null,
        directory = null,
        sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
        generatedSources = QueryDiscoveryInclusionPolicyDocument.INCLUDE,
    )

private val SOURCES =
    mapOf(
        "demo/Use.kt" to
            """
            package demo
            import java.lang.System.nanoTime // 1
            import java.nio.file.Path
            import java.nio.file.Files.readAllLines as lines // 2
            class Worker : Thread() {
                override fun start() {
                    super.start() // 3
                }
            }
            class Quiet : Thread()
            fun use(thread: Thread, quiet: Quiet, unknown: Thread?, list: java.util.ArrayList<String>) {
                thread.start() // 4
                quiet.start() // 5
                unknown?.start() // 6
                thread.apply { start() } // 7
                listOf(thread).forEach(Thread::start) // 8
                println(thread.priority) // 9
                thread.priority = 1 // 10
                nanoTime() // 11
                java.lang.System.nanoTime() // 12
                lines(Path.of("a")) // 13
                list.add("a") // 14
                println("${'$'}{Path.of("b")}") // 15
            }
            val clock: () -> Long = System::nanoTime // 16
            """
                .trimIndent(),
        "demo/Other.java" to
            """
            package demo;
            import static java.lang.System.nanoTime; // 101
            import java.nio.file.Path;
            class Other extends Thread {
                long field = nanoTime(); // 102
                void use(Thread thread, java.util.ArrayList<String> list) {
                    thread.start(); // 103
                    start(); // 104
                    super.start(); // 105
                    Runnable later = thread::start; // 106
                    thread.getPriority(); // 107
                    Path.of("a"); // 108
                    list.add("a"); // 109
                }
            }
            """
                .trimIndent(),
    )

private fun calls(vararg lines: Int) = lines.map { it to CALL }

/** The use of each line, by the number at its end. The Java file comes first. */
private val USES =
    mapOf(
        "v1:library:java_method:java.lang.Thread.start:()" to
            calls(103, 104, 105) + (106 to FUNCTION_VALUE) + calls(3, 4, 5, 6, 7) + (8 to FUNCTION_VALUE),
        "v1:library:java_method:java.lang.Thread.getPriority:()" to calls(107, 9),
        "v1:library:java_method:java.lang.Thread.setPriority:(int)" to calls(10),
        "v1:library:java_method:java.lang.System.nanoTime:()" to
            listOf(101 to MENTION) + calls(102) + (1 to MENTION) + calls(11, 12) + (16 to FUNCTION_VALUE),
        "v1:library:java_method:java.nio.file.Files.readAllLines:(java.nio.file.Path)" to
            listOf(2 to MENTION) + calls(13),
        "v1:library:java_method:java.nio.file.Path.of:(java.lang.String,java.lang.String[])" to calls(108, 13, 15),
        "v1:library:java_method:java.util.ArrayList.add:(java.lang.Object)" to calls(109, 14),
        "v1:library:function:kotlin.io.println:(kotlin.Any?)" to calls(15),
        "v1:library:function:kotlin.collections.forEach:<T>[kotlin.collections.Iterable<T>](" +
            "kotlin.Function1<T,kotlin.Unit>)" to calls(8),
    )

private val UNUSED =
    listOf(
        "v1:library:java_method:java.lang.Thread.interrupt:()",
        "v1:library:java_method:java.lang.System.currentTimeMillis:()",
        "v1:library:java_method:java.nio.file.Path.of:(java.net.URI)",
        "v1:library:function:kotlin.io.println:()",
    )
