package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedDeclaredEffectSet
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectDocumentSource
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFailure
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIngress
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetLoad
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetPath
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.relation.contract.DeclaredEffectSetId
import io.github.amichne.kast.relation.contract.DeclaredEffectSetVersion
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeclaredEffectSetCheckTest {
    private val steps = set("effects/steps.json", "steps.json")
    private val mocks = set("effects/mocks.json", "mocks.json")
    private val malformed =
        DeclaredEffectSetLoad.Rejected(
            path("effects/broken.json"),
            DeclaredEffectSetFailure.MalformedDocument(
                CallbackEffectDocumentSource.EffectSet(path("effects/broken.json"))
            ),
        )

    @Test
    fun `every admitted set with every rule bound is applicable`() {
        val check =
            declaredEffectSetCheck(
                listOf(DeclaredEffectSetLoad.Admitted(steps), DeclaredEffectSetLoad.Admitted(mocks)),
                listOf(
                        bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(steps, "steps-again", "Steps#parallel", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(mocks, "mock-every", "every", 0, CallbackEffectRuleOrigin.LIBRARY),
                    )
                    .let { it to applying(it) },
            )

        assertEquals(
            DeclaredEffectSetCheck.Applicable(
                result(
                    admitted(steps, "steps-run" to workspace, "steps-again" to workspace),
                    admitted(
                        mocks,
                        "mock-every" to
                            DeclaredEffectsCheckRuleBindingDocument.Applies(
                                DeclaredEffectsCheckRuleOriginDocument.LIBRARY
                            ),
                    ),
                )
            ),
            check,
        )
    }

    @Test
    fun `a rejected set and an unbound rule are listed in place beside the rules that bound`() {
        val unresolved = QueryDeclaredEffectSetFailureDocument.RuleUnresolved(reference(steps, "steps-again"))
        val check =
            declaredEffectSetCheck(
                listOf(DeclaredEffectSetLoad.Admitted(steps), malformed),
                listOf(
                        bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        CallbackEffectRuleBinding.Rejected(reference(steps, "steps-again"), unresolved),
                    )
                    .let { it to applying(it) },
            )

        assertEquals(
            DeclaredEffectSetCheck.Rejecting(
                result(
                    admitted(
                        steps,
                        "steps-run" to workspace,
                        "steps-again" to DeclaredEffectsCheckRuleBindingDocument.Invalid(unresolved),
                    ),
                    DeclaredEffectsCheckSetDocument.Rejected(
                        text("effects/broken.json"),
                        QueryDeclaredEffectSetFailureDocument.Malformed(text("effects/broken.json")),
                    ),
                )
            ),
            check,
        )
    }

    /** A `--declared-effects` run that selects both refuses them, so both are listed as rejected with the same pair. */
    @Test
    fun `two rules on one parameter are both rejected, even across sets`() {
        val duplicate =
            QueryDeclaredEffectSetFailureDocument.RuleTargetDuplicate(
                reference(steps, "steps-run"),
                reference(mocks, "mock-every"),
            )
        val check =
            declaredEffectSetCheck(
                listOf(DeclaredEffectSetLoad.Admitted(steps), DeclaredEffectSetLoad.Admitted(mocks)),
                listOf(
                        bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(steps, "steps-again", "Steps#sequential", 1, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(mocks, "mock-every", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                    )
                    .let { it to applying(it) },
            )

        val rejected = DeclaredEffectsCheckRuleBindingDocument.Invalid(duplicate)
        assertEquals(
            DeclaredEffectSetCheck.Rejecting(
                result(
                    admitted(steps, "steps-run" to rejected, "steps-again" to workspace),
                    admitted(mocks, "mock-every" to rejected),
                )
            ),
            check,
        )
    }

    /** A rule the compiler already proves changes nothing, so the check qualifies with its own cause. */
    @Test
    fun `every rule binds but one the compiler proves makes the check compiler proven`() {
        val run = bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE)
        val again = bound(steps, "steps-again", "Steps#parallel", 0, CallbackEffectRuleOrigin.WORKSPACE)
        val check =
            declaredEffectSetCheck(
                listOf(DeclaredEffectSetLoad.Admitted(steps)),
                listOf(run, again) to
                    mapOf(
                        run.declared.identity to CallbackEffectRuleVerdict.Applies,
                        again.declared.identity to
                            CallbackEffectRuleVerdict.CompilerProven(
                                DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER
                            ),
                    ),
            )

        assertEquals(
            DeclaredEffectSetCheck.CompilerProven(
                result(
                    admitted(
                        steps,
                        "steps-run" to workspace,
                        "steps-again" to
                            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                                DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER,
                            ),
                    )
                )
            ),
            check,
        )
    }

    /** A refuted or unproven rule outranks a compiler-proven one: a `--declared-effects` run would not apply it. */
    @Test
    fun `a contradicted or unproven rule rejects the check beside a compiler proven rule`() {
        val run = bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE)
        val again = bound(steps, "steps-again", "Steps#parallel", 0, CallbackEffectRuleOrigin.WORKSPACE)
        val every = bound(mocks, "mock-every", "every", 0, CallbackEffectRuleOrigin.LIBRARY)
        val check =
            declaredEffectSetCheck(
                listOf(DeclaredEffectSetLoad.Admitted(steps), DeclaredEffectSetLoad.Admitted(mocks)),
                listOf(run, again, every) to
                    mapOf(
                        run.declared.identity to CallbackEffectRuleVerdict.Contradicted,
                        again.declared.identity to
                            CallbackEffectRuleVerdict.CompilerProven(DeclaredEffectsCheckRuleProofDocument.SCAN),
                        every.declared.identity to
                            CallbackEffectRuleVerdict.Unproven(
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.LIMIT_REACHED
                            ),
                    ),
            )

        assertEquals(
            DeclaredEffectSetCheck.Rejecting(
                result(
                    admitted(
                        steps,
                        "steps-run" to
                            DeclaredEffectsCheckRuleBindingDocument.Contradicted(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
                            ),
                        "steps-again" to
                            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                                DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                                DeclaredEffectsCheckRuleProofDocument.SCAN,
                            ),
                    ),
                    admitted(
                        mocks,
                        "mock-every" to
                            DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                                DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.LIMIT_REACHED,
                            ),
                    ),
                )
            ),
            check,
        )
    }

    /** Nothing read a bound rule without a verdict, so the check cannot claim that a run applies it. */
    @Test
    fun `a bound rule without a verdict is unproven`() {
        val check =
            declaredEffectSetCheck(
                listOf(DeclaredEffectSetLoad.Admitted(mocks)),
                listOf(bound(mocks, "mock-every", "every", 0, CallbackEffectRuleOrigin.LIBRARY)) to emptyMap(),
            )

        assertEquals(
            DeclaredEffectSetCheck.Rejecting(
                result(
                    admitted(
                        mocks,
                        "mock-every" to
                            DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                                DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED,
                            ),
                    )
                )
            ),
            check,
        )
    }

    private val workspace =
        DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.WORKSPACE)

    private fun declaredEffectSetCheck(
        loads: List<DeclaredEffectSetLoad>,
        read: Pair<List<CallbackEffectRuleBinding>, Map<DeclaredCallbackEffectRuleIdentity, CallbackEffectRuleVerdict>>,
    ) = io.github.amichne.kast.relation.intellij.declaredEffectSetCheck(loads, read.first, read.second)

    private fun applying(bindings: List<CallbackEffectRuleBinding>) =
        bindings.filterIsInstance<CallbackEffectRuleBinding.Bound>().associate {
            it.declared.identity to CallbackEffectRuleVerdict.Applies
        }

    private fun result(vararg sets: DeclaredEffectsCheckSetDocument) = DeclaredEffectsCheckResult.of(sets.toList())

    private fun admitted(
        set: AdmittedDeclaredEffectSet,
        vararg rules: Pair<String, DeclaredEffectsCheckRuleBindingDocument>,
    ): DeclaredEffectsCheckSetDocument =
        DeclaredEffectsCheckSetDocument.Admitted(
            text(set.path.value),
            set.id,
            set.document.set.version,
            set.digest,
            BoundedProtocolList.create(
                    rules.map { (id, binding) -> DeclaredEffectsCheckRuleDocument(ruleId(id), binding) }
                )
                .refined(),
        )

    private fun bound(
        set: AdmittedDeclaredEffectSet,
        rule: String,
        callable: String,
        position: Int,
        origin: CallbackEffectRuleOrigin,
    ) =
        CallbackEffectRuleBinding.Bound(
            reference(set, rule),
            DeclaredCallbackEffectRule(
                DeclaredCallbackEffectRuleIdentity(
                    DeclaredEffectSetId.parse(set.id.value).refined(),
                    DeclaredEffectSetVersion.parse(set.document.set.version.value).refined(),
                    DeclaredEffectSetDigest.parse(set.digest.value).refined(),
                    DeclaredCallbackEffectRuleId.parse(rule).refined(),
                ),
                CompilerSymbolIdentity.parse(callable).refined(),
                ValueArgumentPosition.parse(position).refined(),
                DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE).refined(),
            ),
            origin,
        )

    private fun reference(set: AdmittedDeclaredEffectSet, rule: String) =
        QueryCallbackEffectRuleReferenceDocument(set.id, set.document.set.version, set.digest, ruleId(rule))

    /** Declared effect set bytes are fixture files, admitted through the same ingress a run uses. */
    private fun set(path: String, resource: String): AdmittedDeclaredEffectSet {
        val bytes = checkNotNull(javaClass.getResource("/declared-effects-check/$resource")).readBytes()
        return DeclaredEffectSetIngress.admitSet(path(path), bytes).refined()
    }

    private fun path(raw: String) = DeclaredEffectSetPath.parse(raw).refined()

    private fun ruleId(raw: String) = CallbackEffectRuleIdDocument.parse(raw).refined()

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("fixture value rejected: $failure")
        }
}
