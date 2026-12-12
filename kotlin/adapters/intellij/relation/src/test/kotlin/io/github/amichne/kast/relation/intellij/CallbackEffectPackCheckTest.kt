package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPack
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectDocumentSource
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFailure
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIngress
import io.github.amichne.kast.protocol.contract.CallbackEffectPackLoad
import io.github.amichne.kast.protocol.contract.CallbackEffectPackPath
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckResult
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleUnprovenDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackDigest
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackVersion
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CallbackEffectPackCheckTest {
    private val steps = pack("packs/steps.json", "steps.json")
    private val mocks = pack("packs/mocks.json", "mocks.json")
    private val malformed =
        CallbackEffectPackLoad.Rejected(
            path("packs/broken.json"),
            CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(path("packs/broken.json"))),
        )

    @Test
    fun `every admitted pack with every rule bound is applicable`() {
        val check =
            callbackEffectPackCheck(
                listOf(CallbackEffectPackLoad.Admitted(steps), CallbackEffectPackLoad.Admitted(mocks)),
                listOf(
                        bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(steps, "steps-again", "Steps#parallel", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(mocks, "mock-every", "every", 0, CallbackEffectRuleOrigin.LIBRARY),
                    )
                    .let { it to applying(it) },
            )

        assertEquals(
            CallbackEffectPackCheck.Applicable(
                result(
                    admitted(steps, "steps-run" to workspace, "steps-again" to workspace),
                    admitted(
                        mocks,
                        "mock-every" to PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.LIBRARY),
                    ),
                )
            ),
            check,
        )
    }

    @Test
    fun `a rejected pack and an unbound rule are listed in place beside the rules that bound`() {
        val unresolved = QueryCallbackEffectPackFailureDocument.RuleUnresolved(reference(steps, "steps-again"))
        val check =
            callbackEffectPackCheck(
                listOf(CallbackEffectPackLoad.Admitted(steps), malformed),
                listOf(
                        bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        CallbackEffectRuleBinding.Rejected(reference(steps, "steps-again"), unresolved),
                    )
                    .let { it to applying(it) },
            )

        assertEquals(
            CallbackEffectPackCheck.Rejecting(
                result(
                    admitted(
                        steps,
                        "steps-run" to workspace,
                        "steps-again" to PacksCheckRuleBindingDocument.Rejected(unresolved),
                    ),
                    PacksCheckPackDocument.Rejected(
                        text("packs/broken.json"),
                        QueryCallbackEffectPackFailureDocument.Malformed(text("packs/broken.json")),
                    ),
                )
            ),
            check,
        )
    }

    /** A `--packs` run that selects both refuses them, so both are listed as rejected with the same pair. */
    @Test
    fun `two rules on one parameter are both rejected, even across packs`() {
        val duplicate =
            QueryCallbackEffectPackFailureDocument.RuleTargetDuplicate(
                reference(steps, "steps-run"),
                reference(mocks, "mock-every"),
            )
        val check =
            callbackEffectPackCheck(
                listOf(CallbackEffectPackLoad.Admitted(steps), CallbackEffectPackLoad.Admitted(mocks)),
                listOf(
                        bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(steps, "steps-again", "Steps#sequential", 1, CallbackEffectRuleOrigin.WORKSPACE),
                        bound(mocks, "mock-every", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE),
                    )
                    .let { it to applying(it) },
            )

        val rejected = PacksCheckRuleBindingDocument.Rejected(duplicate)
        assertEquals(
            CallbackEffectPackCheck.Rejecting(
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
            callbackEffectPackCheck(
                listOf(CallbackEffectPackLoad.Admitted(steps)),
                listOf(run, again) to
                    mapOf(
                        run.declared.identity to CallbackEffectRuleVerdict.Applies,
                        again.declared.identity to
                            CallbackEffectRuleVerdict.CompilerProven(PacksCheckRuleProofDocument.INLINE_PARAMETER),
                    ),
            )

        assertEquals(
            CallbackEffectPackCheck.CompilerProven(
                result(
                    admitted(
                        steps,
                        "steps-run" to workspace,
                        "steps-again" to
                            PacksCheckRuleBindingDocument.CompilerProven(
                                PacksCheckRuleOriginDocument.WORKSPACE,
                                PacksCheckRuleProofDocument.INLINE_PARAMETER,
                            ),
                    )
                )
            ),
            check,
        )
    }

    /** A refuted or unproven rule outranks a compiler-proven one: a `--packs` run would not apply it. */
    @Test
    fun `a contradicted or unproven rule rejects the check beside a compiler proven rule`() {
        val run = bound(steps, "steps-run", "Steps#sequential", 0, CallbackEffectRuleOrigin.WORKSPACE)
        val again = bound(steps, "steps-again", "Steps#parallel", 0, CallbackEffectRuleOrigin.WORKSPACE)
        val every = bound(mocks, "mock-every", "every", 0, CallbackEffectRuleOrigin.LIBRARY)
        val check =
            callbackEffectPackCheck(
                listOf(CallbackEffectPackLoad.Admitted(steps), CallbackEffectPackLoad.Admitted(mocks)),
                listOf(run, again, every) to
                    mapOf(
                        run.declared.identity to CallbackEffectRuleVerdict.Contradicted,
                        again.declared.identity to
                            CallbackEffectRuleVerdict.CompilerProven(PacksCheckRuleProofDocument.SCAN),
                        every.declared.identity to
                            CallbackEffectRuleVerdict.Unproven(PacksCheckRuleUnprovenDocument.LIMIT_REACHED),
                    ),
            )

        assertEquals(
            CallbackEffectPackCheck.Rejecting(
                result(
                    admitted(
                        steps,
                        "steps-run" to
                            PacksCheckRuleBindingDocument.Contradicted(PacksCheckRuleOriginDocument.WORKSPACE),
                        "steps-again" to
                            PacksCheckRuleBindingDocument.CompilerProven(
                                PacksCheckRuleOriginDocument.WORKSPACE,
                                PacksCheckRuleProofDocument.SCAN,
                            ),
                    ),
                    admitted(
                        mocks,
                        "mock-every" to
                            PacksCheckRuleBindingDocument.Unproven(
                                PacksCheckRuleOriginDocument.LIBRARY,
                                PacksCheckRuleUnprovenDocument.LIMIT_REACHED,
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
            callbackEffectPackCheck(
                listOf(CallbackEffectPackLoad.Admitted(mocks)),
                listOf(bound(mocks, "mock-every", "every", 0, CallbackEffectRuleOrigin.LIBRARY)) to emptyMap(),
            )

        assertEquals(
            CallbackEffectPackCheck.Rejecting(
                result(
                    admitted(
                        mocks,
                        "mock-every" to
                            PacksCheckRuleBindingDocument.Unproven(
                                PacksCheckRuleOriginDocument.LIBRARY,
                                PacksCheckRuleUnprovenDocument.CAUSE_NOT_CLOSED,
                            ),
                    )
                )
            ),
            check,
        )
    }

    private val workspace = PacksCheckRuleBindingDocument.Bound(PacksCheckRuleOriginDocument.WORKSPACE)

    private fun callbackEffectPackCheck(
        loads: List<CallbackEffectPackLoad>,
        read: Pair<List<CallbackEffectRuleBinding>, Map<DeclaredCallbackEffectRuleIdentity, CallbackEffectRuleVerdict>>,
    ) = io.github.amichne.kast.relation.intellij.callbackEffectPackCheck(loads, read.first, read.second)

    private fun applying(bindings: List<CallbackEffectRuleBinding>) =
        bindings.filterIsInstance<CallbackEffectRuleBinding.Bound>().associate {
            it.declared.identity to CallbackEffectRuleVerdict.Applies
        }

    private fun result(vararg packs: PacksCheckPackDocument) = PacksCheckResult.of(packs.toList())

    private fun admitted(
        pack: AdmittedCallbackEffectPack,
        vararg rules: Pair<String, PacksCheckRuleBindingDocument>,
    ): PacksCheckPackDocument =
        PacksCheckPackDocument.Admitted(
            text(pack.path.value),
            pack.id,
            pack.document.pack.version,
            pack.digest,
            BoundedProtocolList.create(rules.map { (id, binding) -> PacksCheckRuleDocument(ruleId(id), binding) })
                .refined(),
        )

    private fun bound(
        pack: AdmittedCallbackEffectPack,
        rule: String,
        callable: String,
        position: Int,
        origin: CallbackEffectRuleOrigin,
    ) =
        CallbackEffectRuleBinding.Bound(
            reference(pack, rule),
            DeclaredCallbackEffectRule(
                DeclaredCallbackEffectRuleIdentity(
                    DeclaredCallbackEffectPackId.parse(pack.id.value).refined(),
                    DeclaredCallbackEffectPackVersion.parse(pack.document.pack.version.value).refined(),
                    DeclaredCallbackEffectPackDigest.parse(pack.digest.value).refined(),
                    DeclaredCallbackEffectRuleId.parse(rule).refined(),
                ),
                CompilerSymbolIdentity.parse(callable).refined(),
                ValueArgumentPosition.parse(position).refined(),
                DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE).refined(),
            ),
            origin,
        )

    private fun reference(pack: AdmittedCallbackEffectPack, rule: String) =
        QueryCallbackEffectRuleReferenceDocument(pack.id, pack.document.pack.version, pack.digest, ruleId(rule))

    /** Pack bytes are fixture files, admitted through the same ingress a run uses. */
    private fun pack(path: String, resource: String): AdmittedCallbackEffectPack {
        val bytes = checkNotNull(javaClass.getResource("/packs-check/$resource")).readBytes()
        return CallbackEffectPackIngress.admitPack(path(path), bytes).refined()
    }

    private fun path(raw: String) = CallbackEffectPackPath.parse(raw).refined()

    private fun ruleId(raw: String) = CallbackEffectRuleIdDocument.parse(raw).refined()

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("fixture value rejected: $failure")
        }
}
