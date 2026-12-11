package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.relation.intellij.CallbackEffectRuleBinding
import io.github.amichne.kast.relation.intellij.CallbackEffectRuleOrigin
import io.github.amichne.kast.relation.intellij.IntellijCallbackEffectRuleBinder
import io.github.amichne.kast.runtime.hosted.NativePackQuery.budget
import io.github.amichne.kast.runtime.hosted.NativePackQuery.policy
import io.github.amichne.kast.runtime.hosted.NativePackQuery.request
import io.github.amichne.kast.runtime.hosted.packs.HostedCallbackEffectSelection
import io.github.amichne.kast.runtime.hosted.packs.admitCallbackEffectPacks
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/**
 * Rules on compiled callables. A binary `callsInPlace` contract outranks a rule; a contract-free compiled callable is
 * closed by its rule, which names the library artifact the compiler read.
 */
internal class NativeLibraryCallbackEffectPackTest : NativeCallbackEffectPackFixtureTest() {
    /** A binary `callsInPlace` contract outranks a pack: an agreeing rule binds the library but supplies nothing. */
    fun testAPackRuleMatchingABinaryContractKeepsTheBinaryAuthority(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val fixture = prepareBinary(archive, "effects-exactly-once.json")
            val selected =
                (request(QueryCallbackEffectPacksDocument.All).admitCallbackEffectPacks(fixture.workspacePath())
                        as Refinement.Refined)
                    .value as HostedCallbackEffectSelection.Selected
            val bindings =
                (IntellijCallbackEffectRuleBinder.inspect(project, fixture.lease.workspaceRoot, selected.packs)
                        as Refinement.Refined)
                    .value
            assertEquals(
                CallbackEffectRuleOrigin.LIBRARY,
                (bindings.single() as CallbackEffectRuleBinding.Bound).origin,
            )
            val result = complete(fixture)
            val flow =
                result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
                    as QueryCallbackFlowDocument.Observed
            assertTrue(flow.obligations.values.isEmpty())
            val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
            val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.Binary
            assertEquals(archive.classDigest, authority.classDigest.value)
            assertEquals(
                listOf("acme-effects" to emptyList<String>()),
                result.question.completion.packs.values.map { it.id.value to it.rules.values.map { r -> r.id.value } },
            )
        }
    }

    /** A rule that declares a different count than the binary contract is refuted by it. */
    fun testAPackRuleDisagreeingWithABinaryContractIsContradicted(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val fixture = prepareBinary(archive, "effects-at-most-once.json")
            val (protocol, admitted) = admit(fixture)
            val rejection = assertCallbackGraphUnproven(fixture, admitted, protocol)
            val retained = rejection.evidence as QueryCompletionEvidenceDocument.Retained
            val read =
                protocol.execute(
                    request = retained.readRequest(),
                    lease = fixture.lease,
                    budget = budget,
                    policy = policy,
                )
            val flow =
                (read as OperationOutcome.Qualified)
                    .evidence
                    .payload
                    .relationObservations
                    .values
                    .flatMap { it.callbackObservations.values }
                    .single()
                    .flow as QueryCallbackFlowDocument.Observed
            assertEquals(listOf(QueryCallbackFlowCauseDocument.PACK_RULE_CONTRADICTED), flow.obligations.values)
            val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
            val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
            assertEquals("effects.exactly", authority.rule.rule.value)
            assertEquals("AT_MOST_ONCE", binding.invocationKind.name)
        }
    }

    /** The R1 `exactlyOnce` lambda call against the compiled archive that declares `callsInPlace(EXACTLY_ONCE)`. */
    private fun prepareBinary(archive: DeclaredEffectArchive, pack: String): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to DeclaredEffectArchive.resource("Targets.kt").toString(Charsets.UTF_8),
                "Caller.kt" to DeclaredTraceCase.exactlyLambdaFunction.source,
            ),
            pack,
            PackLibraries(classes = listOf(archive.jar)),
        )

    /** A rule on a compiled callable with no contract closes the answer and names the library artifact. */
    fun testALibraryRuleClosesAContractFreeCompiledCallable(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            assertLibraryRuleCloses(prepareOverload(PackLibraries(classes = listOf(archive.jar))))
        }
    }

    /** Attached library sources neither add a second match nor turn the compiled callable into a workspace one. */
    fun testAttachedLibrarySourcesKeepOneLibraryBinding(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val sources = archive.root.resolve("sources")
            Files.createDirectories(sources.resolve("effects"))
            Files.write(
                sources.resolve("effects/DependencyEffects.kt"),
                DeclaredEffectArchive.resource("DependencyEffects.kt"),
            )
            assertLibraryRuleCloses(
                prepareOverload(PackLibraries(classes = listOf(archive.jar), sources = listOf(sources)))
            )
        }
    }

    private suspend fun assertLibraryRuleCloses(fixture: NativeScopedTraceFixture) {
        assertCallbackGraphUnproven(fixture, request())
        val selected =
            (request(QueryCallbackEffectPacksDocument.All).admitCallbackEffectPacks(fixture.workspacePath())
                    as Refinement.Refined)
                .value as HostedCallbackEffectSelection.Selected
        val bindings =
            (IntellijCallbackEffectRuleBinder.inspect(project, fixture.lease.workspaceRoot, selected.packs)
                    as Refinement.Refined)
                .value
        assertEquals(CallbackEffectRuleOrigin.LIBRARY, (bindings.single() as CallbackEffectRuleBinding.Bound).origin)
        val rule = complete(fixture).question.completion.packs.values.single().rules.values.single()
        assertEquals("effects.string", rule.id.value)
        assertEquals("effects.exactlyOnce(kotlin/String,()->kotlin/Unit)", rule.declaration.value)
        val origin = rule.origin as QueryAppliedCallbackEffectOriginDocument.Library
        assertTrue(origin.artifact.value, origin.artifact.value.contains("effects.jar!/effects/"))
    }

    /** The R1 control that calls the contract-free `exactlyOnce(String, () -> Unit)` overload in the archive. */
    private fun prepareOverload(libraries: PackLibraries): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to DeclaredEffectArchive.resource("Targets.kt").toString(Charsets.UTF_8),
                "Caller.kt" to DeclaredEffectArchive.resource("r1-control-string-overload.kt").toString(Charsets.UTF_8),
            ),
            "effects-string-overload.json",
            libraries,
        )
}
