package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.VirtualFile
import io.github.amichne.kast.change.protocol.replacement.CanonicalCallReplacementProtocol
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallArgumentConditionDocument
import io.github.amichne.kast.protocol.contract.CallArgumentDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementDetailDocument
import io.github.amichne.kast.protocol.contract.CallReplacementNameKindDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementReasonDocument
import io.github.amichne.kast.protocol.contract.CallReplacementSiteDocument
import io.github.amichne.kast.protocol.contract.ConstructorArgumentDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.UnsupportedDeclarationShapeDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.query.protocol.evidenceBasis
import kotlinx.coroutines.runBlocking

/** One recipe over real source: the compiler decides each use, and no file changes. */
class NativeCallReplacementTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testEachUseIsAChangeOrAReason() = runBlocking {
        val fixture = fixture(LIBRARY + USES)
        val plan = fixture.plan(fetchRecipe)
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
        assertEquals(
            incomplete(RelationLimitationDocument.UNRESOLVED_TARGET),
            fixture(LIBRARY + ("app/Broken.kt" to broken)).rejection(fetchRecipe),
        )
    }

    fun testALambdaThatNeedsTheOldFunctionKeepsItsCall() = runBlocking {
        val recipe =
            CallReplacementPlanRequest(
                old = keyDocument("v1:function:old.legacyRun:(kotlin.String?,kotlin.Function0<kotlin.String>)"),
                new = keyDocument("v1:function:now.run:(kotlin.Function0<kotlin.String>)"),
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
        val count = keyDocument("v1:function:api.count:(api.FetchKey)")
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
                keyDocument(member),
                UnsupportedDeclarationShapeDocument.NOT_TOP_LEVEL,
            ),
            fixture.rejection(fetchRecipe.copy(new = keyDocument(member))),
        )
        val absent = keyDocument("v1:function:api.absent:(api.FetchKey)")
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

    private fun CallReplacementSiteDocument.place() = "${file.value.substringAfter("/replacement/src/")}:$line"

    private suspend fun NativeScopedTraceFixture.plan(request: CallReplacementPlanRequest): CallReplacementPlanResult =
        when (val outcome = execute(request)) {
            is OperationOutcome.Complete -> outcome.evidence.payload
            is OperationOutcome.Qualified -> error("Partial plan: ${outcome.qualification}")
            is OperationOutcome.Rejected -> error("Rejected: ${outcome.reason}")
        }

    private suspend fun NativeScopedTraceFixture.rejection(request: CallReplacementPlanRequest) =
        when (val outcome = execute(request)) {
            is OperationOutcome.Complete -> error("Plan: ${outcome.evidence.payload.summary.value}")
            is OperationOutcome.Qualified -> error("Partial plan: ${outcome.qualification}")
            is OperationOutcome.Rejected -> outcome.reason
        }

    private suspend fun NativeScopedTraceFixture.execute(request: CallReplacementPlanRequest) =
        CanonicalCallReplacementProtocol(callReplacementReads(policy)).execute(request, lease, lease.evidenceBasis())

    private fun fixture(sources: Map<String, String>): NativeScopedTraceFixture {
        lateinit var sdk: Sdk
        lateinit var base: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            sdk = JavaSdk.getInstance().createJdk("replacement-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            base =
                WriteCommandAction.writeCommandAction(project).compute<VirtualFile, RuntimeException> {
                    getOrCreateProjectBaseDir().createChildDirectory(this, "replacement")
                }
        }
        val (fixture, files) =
            NativeSourceContextFixture(project = project, base = base, module = module, sdk = sdk)
                .prepare(
                    sources = sources + ("gen/Generated.kt" to GENERATED),
                    sourceSets = mapOf("" to "main", "gen" to "generated"),
                    generated = setOf("gen"),
                )
        check(files.isNotEmpty())
        return fixture
    }
}

private val LIBRARY =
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

private val GENERATED =
    """
    package gen
    fun generated() = legacy.legacyFetch("g", null)
    """
        .trimIndent()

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
    gen/Generated.kt:2 GENERATED_SOURCE GENERATED_SOURCE_ROOT
    """
        .trimIndent()
        .lines()

private fun keyDocument(raw: String): DeclarationKeyDocument = DeclarationKeyDocument.parse(raw).packetQueryRefined()

private val fetchRecipe =
    CallReplacementPlanRequest(
        old = keyDocument("v1:function:legacy.legacyFetch:(kotlin.String,kotlin.String?)"),
        new = keyDocument("v1:function:api.fetch:(api.FetchKey)"),
        conditions = nullLiteral("fallback"),
        arguments =
            packetQueryList(
                listOf(
                    CallArgumentDocument(
                        packetQueryText("key"),
                        CallArgumentValueDocument.Construct(
                            keyDocument("v1:constructor:api.FetchKey:(kotlin.String)"),
                            packetQueryList(
                                listOf(ConstructorArgumentDocument(packetQueryText("value"), packetQueryText("id")))
                            ),
                        ),
                    )
                )
            ),
    )

private fun nullLiteral(parameter: String) =
    packetQueryList(
        listOf<CallArgumentConditionDocument>(
            CallArgumentConditionDocument.ArgumentIsNullLiteral(packetQueryText(parameter))
        )
    )

private fun incomplete(limitation: RelationLimitationDocument) =
    CallReplacementPlanRejection.SelectionIncomplete(packetQueryList(listOf(limitation)))

private val policy =
    QueryInvocationPolicy(
        previewRows = NativeScopedTraceFixture.resources.resultLimit,
        previewBytesLimit = NativePacketQueryServices.budget.returnedBytes,
        retainedBytes = NativePacketQueryServices.budget.returnedBytes,
        previewBytes = CanonicalQueryCliDocuments::previewBytes,
    )
