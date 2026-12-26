package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackResultProjectionDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackResultSiteDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.directory
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import io.github.amichne.kast.runtime.hosted.NativeScopedTraceFixture.Companion.SOURCE_DIRECTORY
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import kotlinx.coroutines.runBlocking

/**
 * A storing DSL keeps its lambda and a member runs it later, which the compiler cannot follow. An `INVOKED_BY` rule
 * closes CALLERS under `--declared-effects` and gives a row that names the member as the caller; a callable that never
 * lets the lambda leave refutes the rule.
 */
internal class NativeInvokedByDeclaredEffectSetTest : NativeDeclaredEffectSetFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testAStoringDslRejectsWithoutPacksAndNamesItsInvokerWithThem(): Unit = runBlocking {
        val fixture = prepare(StepsCase.STORING.files, "steps-invoked-by.json")
        val _ = assertCallbackGraphUnproven(fixture, request())
        // The installed guide selects just acme-steps for callers of target inside step { target() }.
        assertInvokerCloses(complete(fixture, sets = NativeDeclaredEffectQuery.named("acme-steps")), StepsNames.MEMBER)
        assertInvokerCloses(complete(fixture), StepsNames.MEMBER)
        assertInvokerSeedsTheLexicalOwner(complete(fixture, output = QueryOutputDocument.Occurrences))
        // `kast declared-effects check` reports the rule the query applied.
        assertEquals(listOf("steps.step" to applies), checkedRules(fixture))
    }

    fun testInvokerScopeKeepsAnEarlierRegistration() = assertScopedInvoker("engine", "client")

    fun testInvokerScopeKeepsALaterRegistration() = assertScopedInvoker("client", "engine")

    fun testInvokerAndRegistrationShareTheSelectedDirectory() = assertScopedInvoker("engine", "engine")

    fun testRegistrationScopeExcludesTheInvoker(): Unit = runBlocking {
        val fixture = scopedFixture("engine", "client")
        val destination = directory("$SOURCE_DIRECTORY/client")
        for (output in listOf(NativeDeclaredEffectQuery.symbols, QueryOutputDocument.Occurrences)) {
            val result = complete(fixture, output = output, destination = destination)
            assertTrue(result.items.values.isEmpty())
            assertTrue(result.question.proofModel.declaredEffectSets.values.single().rules.values.isEmpty())
        }
    }

    fun testInvokerScopeWithoutASetCannotDismissTheRegistration(): Unit = runBlocking {
        val fixture = scopedFixture("engine", "client")
        val rejection =
            assertCallbackGraphUnproven(fixture, request(destination = directory("$SOURCE_DIRECTORY/engine")))
        val registration = checkNotNull(rejection.callbackGraphFailure).subject.occurrence.file.value
        val root = fixture.workspacePath()
        assertEquals(root.resolve("$SOURCE_DIRECTORY/client/Caller.kt"), root.resolve(registration))
    }

    private fun assertScopedInvoker(invoker: String, registration: String): Unit = runBlocking {
        val fixture = scopedFixture(invoker, registration)
        val destination = directory("$SOURCE_DIRECTORY/$invoker")
        val symbols = complete(fixture, destination = destination)
        assertInvokerCloses(symbols, StepsNames.MEMBER)
        assertEquals(destination, symbols.relationObservations.values.single().effectiveDomain.directory)
        val occurrences = complete(fixture, output = QueryOutputDocument.Occurrences, destination = destination)
        assertInvokerSeedsTheLexicalOwner(occurrences)
        val row = (occurrences.items.values.single() as QueryResultItemDocument.Occurrence).relation
        val symbol = symbols.items.values.single() as QueryResultItemDocument.ExactSymbol
        val root = fixture.workspacePath()
        assertEquals(root.resolve("$SOURCE_DIRECTORY/$invoker/Steps.kt"), root.resolve(row.source.file.value))
        assertEquals(root.resolve("$SOURCE_DIRECTORY/$registration/Caller.kt"), root.resolve(row.occurrence.file.value))
        assertEquals(symbol.connections.values.single().attribution, row.attribution)
        assertEquals(symbols.question.proofModel, occurrences.question.proofModel)
    }

    private fun scopedFixture(invoker: String, registration: String): NativeScopedTraceFixture {
        val files =
            StepsCase.STORING.files.map { (name, text) ->
                val directory = if (name == "Caller.kt") registration else invoker
                "$directory/$name" to text
            }
        return prepare(files, "steps-invoked-by.json")
    }

    /** A package owner rules a top-level `step`; the read finds its top-level `run` by the rule's member name. */
    fun testATopLevelStoringDslNamesItsTopLevelInvoker(): Unit = runBlocking {
        val fixture = prepare(topLevelFiles(), "steps-top-level.json")
        val _ = assertCallbackGraphUnproven(fixture, request())
        assertInvokerCloses(complete(fixture), StepsNames.TOP_LEVEL)
        assertEquals(listOf("steps.step" to applies), checkedRules(fixture))
    }

    fun testWrongArityOverloadsDoNotHideTheBoundTopLevelInvoker(): Unit = runBlocking {
        val noise = buildString {
            repeat(WRONG_ARITY_OVERLOADS) { index ->
                appendLine("class P$index")
                appendLine("fun run(p: P$index) = Unit")
            }
        }
        val fixture = prepare(topLevelFiles(noise), "steps-top-level.json")
        assertEquals(listOf("steps.step" to applies), checkedRules(fixture))
        assertInvokerCloses(complete(fixture), StepsNames.TOP_LEVEL)
    }

    /**
     * The rule says only `run` invokes the lambda. A call the compiler proved inside `step` refutes it; closing the
     * answer would drop that call.
     */
    fun testADslThatRunsAndStoresItsLambdaContradictsTheRule(): Unit = runBlocking {
        assertContradicted(StepsCase.RUNNING_AND_STORING)
    }

    /**
     * An exhaustive scan that shows the lambda never leaves `step` refutes the rule; the rule stays in the evidence.
     */
    fun testACallableThatIgnoresTheLambdaContradictsTheRule(): Unit = runBlocking {
        assertContradicted(StepsCase.DISCARDING)
    }

    fun testACallableThatOnlyRunsTheLambdaInPlaceContradictsTheRule(): Unit = runBlocking {
        assertContradicted(StepsCase.RUNNING_ONLY)
    }

    private suspend fun assertContradicted(case: StepsCase) {
        val fixture = prepare(case.files, "steps-invoked-by.json")
        val (protocol, admitted) = admit(fixture)
        val rejection = assertCallbackGraphUnproven(fixture, admitted, protocol)
        val evidence = rejection.evidence as QueryCompletionEvidenceDocument.Retained
        val read =
            protocol.execute(request = evidence.readRequest(), lease = fixture.lease, budget = budget, policy = policy)
        val result = (read as OperationOutcome.Qualified).evidence.payload
        val flow =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
                as QueryCallbackFlowDocument.Observed
        assertEquals(
            "$case",
            listOf(QueryCallbackFlowCauseDocument.DECLARED_EFFECT_CONTRADICTED),
            flow.obligations.values,
        )
        val binding = flow.binding as QueryCallbackBindingDocument.DeclaredInvoker
        assertEquals("steps.step", binding.rule.rule.value)
        // The refuted rule supplied nothing, so the basis names the set and no rule.
        assertEquals(
            listOf("acme-steps" to emptyList<String>()),
            result.question.proofModel.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { rule -> rule.id.value }
            },
        )
        // `kast declared-effects check` reports the refutation the query found, from the rule's parameter alone.
        assertEquals(
            "$case",
            listOf(
                "steps.step" to
                    DeclaredEffectsCheckRuleBindingDocument.Contradicted(
                        DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
                    )
            ),
            checkedRules(fixture),
        )
    }

    private val applies =
        DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE)

    /**
     * A query reads the lambda of a function that returns a function as an immutable value, which no rule closes. The
     * check must say so too, and the query must not name the invoker.
     */
    fun testACallableThatReturnsTheLambdaKeepsTheRuleUnproven(): Unit = runBlocking {
        val fixture = prepare(RETURNING_FILES, "steps-invoked-by.json")
        val (protocol, admitted) = admit(fixture)
        val outcome = protocol.execute(request = admitted, lease = fixture.lease, budget = budget, policy = policy)
        val rows = (outcome as? OperationOutcome.Complete)?.evidence?.payload?.items?.values.orEmpty()
        assertTrue(
            "No row may name the invoker: $rows",
            rows.none { row ->
                row is QueryResultItemDocument.ExactSymbol &&
                    row.connections.values.any { it.attribution is RelationCallerAttributionDocument.CallbackInvoker }
            },
        )
        assertEquals(
            listOf(
                "steps.step" to
                    DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                        DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                        DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED,
                    )
            ),
            checkedRules(fixture),
        )
    }

    fun testAMemberTheOwnerLacksRejectsTheRunBeforeExecution(): Unit = runBlocking {
        val failure = bindingFailure(prepare(StepsCase.STORING.files, "steps-unresolved-member.json"))
        val unresolved = failure as QueryDeclaredEffectSetFailureDocument.RuleUnresolved
        assertEquals("steps.step", unresolved.rule.rule.value)
        assertEquals("acme-steps", unresolved.rule.set.value)
    }

    /** The invoker rule, like an in-place rule, never reaches the Host's shared fact store. */
    fun testAnInvokerSetRunLeavesTheNextRunWithoutSetsUnchanged(): Unit = runBlocking {
        val fixture = prepare(StepsCase.STORING.files, "steps-invoked-by.json")
        val summaries = fixture.hostedSummaries(MovingLiveReadAuthorityFixture(fixture.lease.workspaceRoot).admit())
        val unpacked = fixture.protocol(summaries = summaries)
        val before = assertCallbackGraphUnproven(fixture, request(), unpacked)
        val first = complete(fixture, summaries)
        val after = assertCallbackGraphUnproven(fixture, request(), unpacked)
        assertEquals(before.model, after.model)
        assertEquals(before.cause, after.cause)
        assertEquals(
            (before.evidence as QueryCompletionEvidenceDocument.Retained).question,
            (after.evidence as QueryCompletionEvidenceDocument.Retained).question,
        )
        assertEquals(first.question, complete(fixture, summaries).question)
    }

    /** IMPACT starts at the lexical owner, which makes the call; the invoker only runs the lambda. */
    private fun assertInvokerSeedsTheLexicalOwner(complete: QueryRunResult) {
        val row = complete.items.values.single() as QueryResultItemDocument.Occurrence
        assertTrue(row.relation.attribution is RelationCallerAttributionDocument.CallbackInvoker)
        val seed = (row.producer as QueryOccurrenceProducerDocument.Seed).seed
        assertFalse(seed.enclosing == row.relation.source.selector)
        assertEquals(row.relation.target.selector, seed.callable)
    }

    private fun assertInvokerCloses(complete: QueryRunResult, names: StepsNames) {
        // The invoker is the caller: the one row names it and the rule that says it runs the stored lambda.
        val row = complete.items.values.single() as QueryResultItemDocument.ExactSymbol
        val signature = row.signature as CompilerSignatureDocument.Function
        assertEquals(names.run, signature.qualifiedIdentity.value)
        assertTrue(signature.valueParameters.values.isEmpty())
        val attribution =
            row.connections.values.single().attribution as RelationCallerAttributionDocument.CallbackInvoker
        assertEquals("steps.step", attribution.rule.rule.value)
        val callback = complete.relationObservations.values.flatMap { it.callbackObservations.values }.single()
        assertEquals(
            "consumer.build",
            declaredIdentity(callback.lexicalOwner.compilerTarget.compilerEvidence.signature),
        )
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        assertEquals(QueryCallbackInvocationScanDocument.EXHAUSTIVE, flow.scan)
        val binding = flow.binding as QueryCallbackBindingDocument.DeclaredInvoker
        assertEquals(names.step, declaredIdentity(binding.target.compilerEvidence.signature))
        assertEquals(names.run, declaredIdentity(binding.invoker.compilerEvidence.signature))
        val projection = callback.resultProjection as QueryCallbackResultProjectionDocument.Admitted
        val site = (projection.site as QueryCallbackResultSiteDocument.Occurrence).occurrence
        assertEquals(binding.invoker.file, site.file)
        assertEquals(binding.invoker.range, site.range)
        assertEquals("consumer.build", declaredIdentity(binding.owner.compilerTarget.compilerEvidence.signature))
        assertEquals("steps.step", binding.rule.rule.value)
        val completion = complete.question.proofModel
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, completion.id)
        val rule = completion.declaredEffectSets.values.single().rules.values.single()
        assertEquals("steps.step", rule.id.value)
        assertEquals("${names.step}(()->kotlin/Unit)", rule.declaration.value)
        assertEquals(QueryAppliedCallbackEffectOriginDocument.Workspace, rule.origin)
    }
}

private const val STEPS_TARGETS =
    """
package proof

fun target(): Int = 1
"""

private const val STEPS_CALLER =
    """
package consumer

import steps.Steps

fun build(steps: Steps) {
    steps.step { proof.target() }
}
"""

/** The qualified names of `step` and `run`, as members of `Steps` or as top-level functions in `steps`. */
private enum class StepsNames(val step: String, val run: String) {
    MEMBER("steps.Steps.step", "steps.Steps.run"),
    TOP_LEVEL("steps.step", "steps.run"),
}

private const val WRONG_ARITY_OVERLOADS = 65

private fun topLevelFiles(overloads: String = "") =
    listOf(
        "Targets.kt" to STEPS_TARGETS,
        "Steps.kt" to
            """
package steps

private val blocks = mutableListOf<() -> Unit>()

fun step(block: () -> Unit) {
    blocks.add(block)
}

$overloads
fun run() {
    for (block in blocks) block()
}
""",
        "Caller.kt" to
            """
package consumer

import steps.step

fun build() {
    step { proof.target() }
}
""",
    )

/** `step` keeps the lambda for `run` and also returns it. */
private val RETURNING_FILES =
    listOf(
        "Targets.kt" to STEPS_TARGETS,
        "Steps.kt" to
            """
package steps

class Steps {
    private val blocks = mutableListOf<() -> Unit>()

    fun step(block: () -> Unit): () -> Unit {
        blocks.add(block)
        return block
    }

    fun run() {
        for (block in blocks) block()
    }
}
""",
        "Caller.kt" to STEPS_CALLER,
    )

private enum class StepsCase(step: String) {
    /** `step` keeps the lambda; `run` invokes every kept lambda later. */
    STORING("blocks.add(block)"),

    /** `step` runs the lambda once and keeps it for `run`, which refutes a rule that says only `run` invokes it. */
    RUNNING_AND_STORING("block()\n        blocks += block"),

    /** `step` never uses the lambda, which refutes a rule that says `run` invokes it. */
    DISCARDING(""),

    /** `step` runs the lambda itself and never keeps it, which also refutes the rule. */
    RUNNING_ONLY("block()");

    val files: List<Pair<String, String>> =
        listOf(
            "Targets.kt" to STEPS_TARGETS,
            "Steps.kt" to
                """
package steps

class Steps {
    private val blocks = mutableListOf<() -> Unit>()

    fun step(block: () -> Unit) {
        $step
    }

    fun run() {
        for (block in blocks) block()
    }
}
""",
            "Caller.kt" to STEPS_CALLER,
        )
}
