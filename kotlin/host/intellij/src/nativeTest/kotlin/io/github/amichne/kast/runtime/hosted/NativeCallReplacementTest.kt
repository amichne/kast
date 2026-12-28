package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementDetailDocument
import io.github.amichne.kast.protocol.contract.CallReplacementNameKindDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementReasonDocument
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeProblemDocument
import io.github.amichne.kast.protocol.contract.ConstructorArgumentDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.UnsupportedDeclarationShapeDocument
import kotlinx.coroutines.runBlocking

/** One recipe over real source: the compiler decides each use, and no file changes. */
class NativeCallReplacementTest : NativeCallReplacementFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEachUseIsAChangeOrAReason() = runBlocking {
        val fixture = fixture(LIBRARY + USES)
        val plan = fixture.plan(fetchRecipe, listOf(fixture.waived("app/Waived.kt", "val waived")))
        assertEquals(CHANGES, plan.changes.values.map { "${it.site.place()} ${it.before.value} => ${it.after.value}" })
        assertEquals(RESIDUE, plan.unchanged.values.map { "${it.site.place()} ${it.reason} ${it.detail}" })
        assertEquals(CallReplacementReasonDocument.entries, plan.reasons.values.map { it.reason })
        assertEquals(
            "${CHANGES.size + RESIDUE.size} selected = ${CHANGES.size} changed + ${RESIDUE.size} residue",
            plan.summary.value,
        )
        assertTrue(plan.nameOnly.values.all { it.kind == CallReplacementNameKindDocument.IMPORT })
    }

    fun testAnUnprovenSelectionGivesNoPlan() = runBlocking {
        val many = (1..101).joinToString("\n") { "fun call$it() = legacy.legacyFetch(\"$it\", null)" }
        assertEquals(
            incomplete(RelationLimitationDocument.RESULT_LIMIT_REACHED),
            fixture(LIBRARY + ("app/Many.kt" to "package app\n$many\n")).rejection(fetchRecipe),
        )
    }

    fun testACallThatDoesNotCompileGivesNoPlan() = runBlocking {
        val broken =
            "package app\nval good = legacy.legacyFetch(\"a\", null)\nval wrong = legacy.legacyFetch(\"b\", null, 3)\n"
        // An annotation processor generates `Made`, so its call belongs to a class that Java source does not hold.
        val java =
            "package app;\nclass Broken {\n  String use() { return legacy.LegacyKt.legacyFetch(\"j\", null, 3); }\n" +
                "  String made(Made made) { return made.legacyFetch(\"j\", null, 3); }\n}\n"
        val sources = mapOf("app/Broken.java" to java, "app/Broken.kt" to broken)
        when (val rejection = fixture(LIBRARY + sources).rejection(fetchRecipe)) {
            is CallReplacementPlanRejection.SelectionIncomplete ->
                assertEquals(
                    sources.keys.map { "$it legacyFetch UNRESOLVED_TARGET" },
                    rejection.omissionSamples.listed.values.map { sample ->
                        val file = sample.file.value.substringAfter("/replacement/src/")
                        val name = sources.getValue(file).substring(sample.start.value, sample.end.value)
                        "$file $name ${sample.reason}"
                    },
                )
            is CallReplacementPlanRejection.Recipe,
            is CallReplacementPlanRejection.DeclarationKey,
            is CallReplacementPlanRejection.DeclarationUnsupported,
            is CallReplacementPlanRejection.SourceRootsNotImported,
            is CallReplacementPlanRejection.Read -> fail("$rejection")
        }
    }

    fun testBuildOutputThatNoModelMarksKeepsItsCalls() = runBlocking {
        val output = "build/generated/plain"
        val call = "val plain = legacy.legacyFetch(\"p\", null)\n"
        val fixture = fixture(LIBRARY + ("$output/Plain.kt" to call) + ("app/Written.kt" to call))
        importBuildOutput(output)
        val plan = fixture.plan(fetchRecipe)
        assertEquals(
            listOf("app/Written.kt:1"),
            plan.changes.values.map { it.site.place() }.filterNot { it.startsWith("legacy/") },
        )
        assertEquals(
            listOf(
                "$output/Plain.kt:1 GENERATED_SOURCE GENERATED_SOURCE_ROOT",
                "gen/Generated.kt:2 GENERATED_SOURCE GENERATED_SOURCE_ROOT",
            ),
            plan.unchanged.values.map { "${it.site.place()} ${it.reason} ${it.detail}" }.filterNot { "api/" in it },
        )
    }

    fun testALambdaThatNeedsTheOldFunctionKeepsItsCall() = runBlocking {
        val recipe =
            CallReplacementRecipeDocument(
                old = declarationKey("v1:function:old.legacyRun:(kotlin.String?,kotlin.Function0<kotlin.String>)"),
                new = declarationKey("v1:function:now.run:(kotlin.Function0<kotlin.String>)"),
                conditions = nullLiteral("tag"),
                arguments =
                    packetQueryList(
                        listOf(
                            CallArgumentDocument(
                                packetQueryText("work"),
                                CallArgumentValueDocument.Argument(packetQueryText("work")),
                            )
                        )
                    ),
            )
        val plan = fixture(LAMBDAS).plan(recipe)
        assertEquals(
            listOf("""app/Run.kt:3 legacyRun(null) { "x" } => now.run({ "x" })"""),
            plan.changes.values.map { "${it.site.place()} ${it.before.value} => ${it.after.value}" },
        )
        assertEquals(
            listOf("4", "5").map { line -> "app/Run.kt:$line POSTCONDITION_FAILED COMPILER_ERROR" },
            plan.unchanged.values.map { "${it.site.place()} ${it.reason} ${it.detail}" },
        )
    }

    fun testAnotherResultTypeKeepsEachCall() = runBlocking {
        val calls =
            "package app\nval text = legacy.legacyFetch(\"a\", null)\nfun unused() { legacy.legacyFetch(\"b\", null) }\n"
        val count = declarationKey("v1:function:api.count:(api.FetchKey)")
        val plan = fixture(LIBRARY + ("app/Calls.kt" to calls)).plan(fetchRecipe.copy(new = count))
        assertEquals(0, plan.changed)
        assertEquals(
            listOf(
                CallReplacementReasonDocument.POSTCONDITION_FAILED to CallReplacementDetailDocument.RESULT_TYPE_DIFFERS
            ),
            plan.unchanged.values.filter { "app/" in it.site.file.value }.map { it.reason to it.detail }.distinct(),
        )
    }

    fun testADeclarationThatNoRecipeCanCallStopsTheRun() = runBlocking {
        val fixture = fixture(LIBRARY)
        val member = "v1:function:api.Client.fetch:(api.FetchKey)"
        assertEquals(
            CallReplacementPlanRejection.DeclarationUnsupported(
                declarationKey(member),
                UnsupportedDeclarationShapeDocument.NOT_TOP_LEVEL,
            ),
            fixture.rejection(fetchRecipe.copy(new = declarationKey(member))),
        )
        val compiled = declarationKey("v1:library:function:kotlin.io.println:(kotlin.Any?)")
        for (recipe in listOf(fetchRecipe.copy(old = compiled), fetchRecipe.copy(new = compiled))) assertEquals(
            CallReplacementPlanRejection.Recipe(CallReplacementRecipeProblemDocument.NOT_IN_SOURCE, compiled),
            fixture.rejection(recipe),
        )
        val absent = declarationKey("v1:function:api.absent:(api.FetchKey)")
        when (val missing = fixture.rejection(fetchRecipe.copy(new = absent))) {
            is CallReplacementPlanRejection.DeclarationKey ->
                assertEquals(absent to DeclarationKeyRejectionReason.NOT_FOUND, missing.key to missing.reason)
            is CallReplacementPlanRejection.Recipe,
            is CallReplacementPlanRejection.DeclarationUnsupported,
            is CallReplacementPlanRejection.SelectionIncomplete,
            is CallReplacementPlanRejection.SourceRootsNotImported,
            is CallReplacementPlanRejection.Read -> fail("$missing")
        }
    }
}

/** The functions of [fetchRecipe]. */
internal val LIBRARY =
    mapOf(
        "legacy/Legacy.kt" to
            """
            package legacy
            fun legacyFetch(id: String = "x", fallback: String?): String = id + fallback
            fun legacyFetch(id: Int): String = legacyFetch("${'$'}id", null)
            """
                .trimIndent(),
        "api/Api.kt" to
            """
            package api
            class FetchKey(val value: String)
            internal fun fetch(key: FetchKey): String = if (key.value == "") legacy.legacyFetch("", null) else key.value
            fun count(key: FetchKey): Int = key.value.length
            class Client { fun fetch(key: FetchKey): String = key.value }
            """
                .trimIndent(),
    )

private val LAMBDAS =
    mapOf(
        "old/Old.kt" to "package old\ninline fun legacyRun(tag: String?, work: () -> String): String = work()\n",
        "now/Now.kt" to "package now\nfun run(work: () -> String): String = work()\n",
        "app/Run.kt" to
            """
            package app
            import old.legacyRun
            val result = legacyRun(null) { "x" }
            val labeled = legacyRun(null) { if (result == "o") return@legacyRun "q"; "x" }
            fun outer(): String { return legacyRun(null) { return "n" } }
            """
                .trimIndent(),
    )

private val USES =
    mapOf(
        "app/Calls.kt" to
            """
            package app
            import legacy.legacyFetch
            fun next(): String = "n"
            val pair = legacyFetch("a", null) + legacyFetch("b", "x")
            val named = legacyFetch(fallback = null, id = next())
            val nested = legacyFetch(legacyFetch("in", null), null)
            val reference: (String, String?) -> String = ::legacyFetch
            val unknown = legacyFetch("c", next().takeIf { false })
            val omitted = legacyFetch(fallback = null)
            val comment = legacyFetch("d", /* no fallback */ null)
            inline fun open() = legacyFetch("e", null)
            val other = legacyFetch(1)
            val aliased: (Int) -> String = ::legacyFetch
            private fun <T> of(value: T): T = value
            val inferred = of(legacyFetch(of("f"), null)).length
            val elvis = legacyFetch(null ?: "g", (null))
            val trailing = legacyFetch(
                "h",
                null, // the end
            )
            val chain = legacyFetch("i", null).trim().let { legacyFetch(it, null) }
            fun legacyFetch(id: String) = legacyFetch(id, null)
            """
                .trimIndent(),
        "app/Alias.kt" to
            """
            package app
            import legacy.legacyFetch as old
            val aliased = old("a", null)
            val joined = listOf("b", "c").joinToString(separator = "-") { it }
            """
                .trimIndent(),
        "app/Shadow.kt" to
            """
            package app
            fun shadow(): String {
                fun fetch(key: api.FetchKey): Int = key.value.length
                class FetchKey(val value: Int)
                return legacy.legacyFetch("s${'$'}{fetch(api.FetchKey(""))}", null)
            }
            fun captured(api: String): String = legacy.legacyFetch(api, null)
            """
                .trimIndent(),
        "app/Busy.kt" to
            """
            package app
            import legacy.legacyFetch
            typealias Text = StringBuilder
            enum class Mode { ON, OFF }
            data class Two(val one: String, val two: String)
            class Busy(private val names: List<String>) {
                private val lazyName by lazy { legacyFetch("lazy", null) }
                private val handler: (String) -> String = { it }
                override fun toString(): String = super.toString()
                fun run(mode: Mode): String {
                    val (one, two) = Two(legacyFetch("one", null), this.lazyName)
                    val text = Text()
                    val job = Runnable { text.append(legacyFetch(one, null)) }
                    val order = java.util.Comparator<String> { a, b -> a.compareTo(b) }
                    var count = 0
                    outer@ for ((index, name) in names.withIndex()) {
                        if (index > 3 || name in setOf("x")) break@outer
                        count += index
                        text.append(names[index]).append(handler(name)).append(handler.invoke(name))
                    }
                    job.run()
                    val made = object : Runnable { override fun run() { legacyFetch("made", null).also { text.append(it) } } }
                    made.run()
                    val upper = names.sortedWith(order).map(String::uppercase).map(::Two2)
                    return when (mode) {
                        Mode.ON -> legacyFetch(id = two, fallback = null)
                        else -> "${'$'}{legacyFetch("t", null)} ${'$'}count ${'$'}upper ${'$'}{Mode.values().size}"
                    }
                }
            }
            class Two2(val value: String)
            """
                .trimIndent(),
        "app/Waived.kt" to "package app\nval waived = legacy.legacyFetch(\"w\", null)\n",
        "app/JavaUse.java" to
            """
            package app;
            class JavaUse { String use() { return legacy.LegacyKt.legacyFetch("j", null); } }
            """
                .trimIndent(),
    )

private val CHANGES =
    """
    app/Alias.kt:3 old("a", null) => api.fetch(api.FetchKey("a"))
    app/Busy.kt:7 legacyFetch("lazy", null) => api.fetch(api.FetchKey("lazy"))
    app/Busy.kt:11 legacyFetch("one", null) => api.fetch(api.FetchKey("one"))
    app/Busy.kt:13 legacyFetch(one, null) => api.fetch(api.FetchKey(one))
    app/Busy.kt:22 legacyFetch("made", null) => api.fetch(api.FetchKey("made"))
    app/Busy.kt:26 legacyFetch(id = two, fallback = null) => api.fetch(api.FetchKey(two))
    app/Busy.kt:27 legacyFetch("t", null) => api.fetch(api.FetchKey("t"))
    app/Calls.kt:4 legacyFetch("a", null) => api.fetch(api.FetchKey("a"))
    app/Calls.kt:5 legacyFetch(fallback = null, id = next()) => api.fetch(api.FetchKey(next()))
    app/Calls.kt:6 legacyFetch(legacyFetch("in", null), null) => api.fetch(api.FetchKey(api.fetch(api.FetchKey("in"))))
    app/Calls.kt:6 legacyFetch("in", null) => api.fetch(api.FetchKey("in"))
    app/Calls.kt:15 legacyFetch(of("f"), null) => api.fetch(api.FetchKey(of("f")))
    app/Calls.kt:16 legacyFetch(null ?: "g", (null)) => api.fetch(api.FetchKey(null ?: "g"))
    app/Calls.kt:21 legacyFetch("i", null) => api.fetch(api.FetchKey("i"))
    app/Calls.kt:21 legacyFetch(it, null) => api.fetch(api.FetchKey(it))
    app/Calls.kt:22 legacyFetch(id, null) => api.fetch(api.FetchKey(id))
    app/Shadow.kt:5 legacy.legacyFetch("s${'$'}{fetch(api.FetchKey(""))}", null) => api.fetch(api.FetchKey("s${'$'}{fetch(api.FetchKey(""))}"))
    legacy/Legacy.kt:3 legacyFetch("${'$'}id", null) => api.fetch(api.FetchKey("${'$'}id"))
    """
        .trimIndent()
        .lines()

private val RESIDUE =
    """
    api/Api.kt:3 CONFLICT INSIDE_REPLACEMENT
    app/Calls.kt:4 PRECONDITION_FALSE ARGUMENT_NOT_NULL_LITERAL
    app/Calls.kt:7 PRECONDITION_FALSE CALLABLE_REFERENCE
    app/Calls.kt:8 PRECONDITION_FALSE ARGUMENT_NOT_NULL_LITERAL
    app/Calls.kt:9 PRECONDITION_UNKNOWN ARGUMENT_OMITTED
    app/Calls.kt:10 CONFLICT COMMENT_LOST
    app/Calls.kt:11 POSTCONDITION_FAILED COMPILER_ERROR
    app/Calls.kt:17 CONFLICT COMMENT_LOST
    app/JavaUse.java:2 PRECONDITION_FALSE JAVA_SOURCE
    app/Shadow.kt:7 CONFLICT NAME_CAPTURED
    app/Waived.kt:2 WAIVED RULE_WAIVER
    gen/Generated.kt:2 GENERATED_SOURCE GENERATED_SOURCE_ROOT
    """
        .trimIndent()
        .lines()

internal val fetchRecipe =
    CallReplacementRecipeDocument(
        old = declarationKey("v1:function:legacy.legacyFetch:(kotlin.String,kotlin.String?)"),
        new = declarationKey("v1:function:api.fetch:(api.FetchKey)"),
        conditions = nullLiteral("fallback"),
        arguments =
            packetQueryList(
                listOf(
                    CallArgumentDocument(
                        packetQueryText("key"),
                        CallArgumentValueDocument.Construct(
                            declarationKey("v1:constructor:api.FetchKey:(kotlin.String)"),
                            packetQueryList(
                                listOf(ConstructorArgumentDocument(packetQueryText("value"), packetQueryText("id")))
                            ),
                        ),
                    )
                )
            ),
    )

private fun incomplete(limitation: RelationLimitationDocument) =
    CallReplacementPlanRejection.SelectionIncomplete(packetQueryList(listOf(limitation)))
