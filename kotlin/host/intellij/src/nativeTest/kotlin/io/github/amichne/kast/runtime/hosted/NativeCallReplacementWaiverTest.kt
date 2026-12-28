package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementReadFailureDocument
import io.github.amichne.kast.protocol.contract.CallReplacementReasonDocument
import io.github.amichne.kast.protocol.contract.WaivedCallDocument
import kotlinx.coroutines.runBlocking

/** A call that a person accepts stays, and each call around it is decided as before. */
class NativeCallReplacementWaiverTest : NativeCallReplacementFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testAWaivedCallStaysAsItIsInsideAndAroundAChange() = runBlocking {
        val fixture = fixture(LIBRARY + ("app/Kept.kt" to NESTED))
        val plan =
            fixture.plan(
                fetchRecipe,
                listOf(
                    fixture.waived("app/Kept.kt", "val around"),
                    fixture.waived("app/Kept.kt", "legacyFetch(\"inside\""),
                ),
            )
        assertEquals(
            listOf(
                """app/Kept.kt:3 legacyFetch("in", null) => api.fetch(api.FetchKey("in"))""",
                """app/Kept.kt:4 legacyFetch(legacyFetch("inside", null), null) => """ +
                    """api.fetch(api.FetchKey(legacyFetch("inside", null)))""",
            ),
            plan.changes.values
                .map { "${it.site.place()} ${it.before.value} => ${it.after.value}" }
                .filter { it.startsWith("app/") },
        )
        val waived = plan.unchanged.values.filter { it.reason == CallReplacementReasonDocument.WAIVED }
        assertEquals(
            listOf(
                """app/Kept.kt:3 legacyFetch(legacyFetch("in", null), null)""",
                """app/Kept.kt:4 legacyFetch("inside", null)""",
            ),
            waived.map { "${it.site.place()} ${it.text.value}" },
        )
        assertEquals(listOf(WAIVER, WAIVER), waived.map { it.waiver })
    }

    /** The person decided first, so the answer gives the waiver and not what the recipe says about the call. */
    fun testAWaiverIsTheReasonOfACallThatTheRecipeKeepsToo() = runBlocking {
        val sources =
            mapOf(
                "app/Other.kt" to "package app\nval other = legacy.legacyFetch(\"a\", \"b\")\n",
                "app/Use.java" to
                    "package app;\nclass Use { String use() { return legacy.LegacyKt.legacyFetch(\"j\", null); } }\n",
            )
        val fixture = fixture(LIBRARY + sources)
        val places = sources.keys + "gen/Generated.kt"
        val plan = fixture.plan(fetchRecipe, places.map { fixture.waived(it, "legacy.") })
        assertEquals(
            places.map { "$it:2 WAIVED" },
            plan.unchanged.values.map { "${it.site.place()} ${it.reason}" }.filterNot { it.startsWith("api/") },
        )
    }

    fun testAWaivedCallThatIsNoUseInThisSourceGivesNoPlan() = runBlocking {
        val fixture = fixture(LIBRARY + ("app/Kept.kt" to NESTED))
        val declaration = fixture.issuedOccurrence(file = "app/Kept.kt", place = "val around", name = "around")
        for (call in listOf(declaration, packetQueryText("candidate:v5:unknown"))) assertEquals(
            CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.WORKSPACE_CHANGED),
            fixture.rejection(fetchRecipe, listOf(WaivedCallDocument(call, WAIVER))),
        )
    }
}

private val NESTED =
    """
    package app
    import legacy.legacyFetch
    val around = legacyFetch(legacyFetch("in", null), null)
    val holds = legacyFetch(legacyFetch("inside", null), null)
    """
        .trimIndent()
