package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.WeakestCallbackEvidenceDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import io.github.amichne.kast.symbol.contract.DeclarationOverload
import io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.declarationOverload
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

private const val EFFECTS = "effects/DependencyEffects.kt"

/**
 * Rules on compiled callables. A binary `callsInPlace` contract outranks a rule; a contract-free compiled callable is
 * closed by its rule, which names the library artifact the compiler read.
 */
internal class NativeLibraryDeclaredEffectSetTest : NativeDeclaredEffectSetFixtureTest() {
    /** A binary `callsInPlace` contract outranks a set: an agreeing rule binds the library but supplies nothing. */
    fun testADeclaredEffectMatchingABinaryContractKeepsTheBinaryAuthority(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val fixture = prepareBinary(archive, "effects-exactly-once.json")
            assertLibraryBinding(
                fixture,
                DeclaredEffectsCheckRuleBindingDocument.AlreadyAnswered(
                    DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                    InPlaceProofKind.BINARY_CONTRACT,
                ),
            )
            val result = complete(fixture)
            val callback = result.relationObservations.values.flatMap { it.callbackObservations.values }.single()
            // The binary contract proves the lambda runs in place, so the lexical owner is the named caller.
            val owner = callback.lexicalOwner.compilerTarget.compilerEvidence.signature
            assertEquals(
                listOf(
                    owner to
                        RelationCallerAttributionDocument.CallbackInPlace(
                            CallbackInPlaceProofDocument.BinaryContract,
                            CallbackEvidenceClassDocument.ASSERTED_CONTRACT,
                        )
                ),
                result.rows(),
            )
            assertEquals(
                WeakestCallbackEvidenceDocument.Weakest(CallbackEvidenceClassDocument.ASSERTED_CONTRACT),
                result.question.proofModel.weakestCallbackEvidence,
            )
            val flow = callback.flow as QueryCallbackFlowDocument.Observed
            assertTrue(flow.obligations.values.isEmpty())
            val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
            val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.Binary
            assertEquals(archive.classDigest, authority.classDigest.value)
            assertEquals(
                listOf("acme-effects" to emptyList<String>()),
                result.question.proofModel.declaredEffectSets.values.map { set ->
                    set.id.value to set.rules.values.map { rule -> rule.id.value }
                },
            )
        }
    }

    /** A rule that declares a different count than the binary contract is refuted by it. */
    fun testADeclaredEffectDisagreeingWithABinaryContractIsContradicted(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val fixture = prepareBinary(archive, "effects-at-most-once.json")
            assertLibraryBinding(
                fixture,
                DeclaredEffectsCheckRuleBindingDocument.Contradicted(DeclaredEffectsCheckRuleOriginDocument.LIBRARY),
            )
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
            assertEquals(listOf(QueryCallbackFlowCauseDocument.DECLARED_EFFECT_CONTRADICTED), flow.obligations.values)
            val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
            val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
            assertEquals("effects.exactly", authority.rule.rule.value)
            assertEquals("AT_MOST_ONCE", binding.invocationKind.name)
        }
    }

    /** The R1 `exactlyOnce` lambda call against the compiled archive that declares `callsInPlace(EXACTLY_ONCE)`. */
    private fun prepareBinary(archive: DeclaredEffectArchive, set: String): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to DeclaredEffectArchive.resource("Targets.kt").toString(Charsets.UTF_8),
                "Caller.kt" to DeclaredTraceCase.exactlyLambdaFunction.source,
            ),
            set,
            EffectSetLibraries(classes = listOf(archive.jar)),
        )

    /** A rule on a compiled callable with no contract closes the answer and names the library artifact. */
    fun testALibraryRuleClosesAContractFreeCompiledCallable(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            assertLibraryRuleCloses(prepareOverload(EffectSetLibraries(classes = listOf(archive.jar))))
        }
    }

    fun testWorkspaceAndLibraryDeclarationsWithTheSameSignatureAreAmbiguous(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val workspace =
                """
                package effects
                private fun exactlyOnce(marker: String, block: () -> Unit) {
                    if (marker.isNotEmpty()) block()
                }
                """
                    .trimIndent()
            val fixture =
                prepare(
                    listOf("Workspace.kt" to workspace),
                    "effects-string-overload.json",
                    EffectSetLibraries(classes = listOf(archive.jar)),
                )
            val failure = bindingFailure(fixture) as QueryDeclaredEffectSetFailureDocument.RuleAmbiguous
            assertEquals("acme-effects", failure.rule.set.value)
            assertEquals("effects.string", failure.rule.rule.value)
            assertEquals(
                listOf("effects.string" to DeclaredEffectsCheckRuleBindingDocument.Invalid(failure)),
                checkedRules(fixture),
            )
        }
    }

    /** Attached library sources neither add a second match nor turn the compiled callable into a workspace one. */
    fun testAttachedLibrarySourcesKeepOneLibraryBinding(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val sources = attachedSources(archive)
            assertLibraryRuleCloses(
                prepareOverload(EffectSetLibraries(classes = listOf(archive.jar), sources = listOf(sources)))
            )
        }
    }

    /**
     * An index gives the compiled and the attached declaration of one function in no fixed order, and the session of a
     * workspace file cannot read the attached one. This case selects the attached one.
     */
    fun testAnAttachedLibraryDeclarationStatesNoOverload(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val sources = attachedSources(archive)
            val _ = prepareOverload(EffectSetLibraries(classes = listOf(archive.jar), sources = listOf(sources)))
            readAction {
                val attached = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(sources.resolve(EFFECTS)))
                val file =
                    SymbolDiscoveryFileIdentity.External(
                        DetachedVirtualFileUrl.parse(attached.url).packetQueryRefined()
                    )
                val caller =
                    FilenameIndex.getVirtualFilesByName("Caller.kt", GlobalSearchScope.projectScope(project)).single()

                analyze(kotlinFile(caller)) {
                    for (function in
                        kotlinFile(attached).declarations.filterIsInstance<KtNamedFunction>()) assertEquals(
                        DeclarationOverload.Unstated,
                        declarationOverload(function, file),
                    )
                }
            }
        }
    }

    private fun kotlinFile(file: VirtualFile): KtFile =
        checkNotNull(PsiManager.getInstance(project).findFile(file) as? KtFile)

    private fun attachedSources(archive: DeclaredEffectArchive): Path {
        val sources = archive.root.resolve("sources")
        Files.createDirectories(sources.resolve(EFFECTS).parent)
        Files.write(sources.resolve(EFFECTS), DeclaredEffectArchive.resource("DependencyEffects.kt"))
        return sources
    }

    /**
     * `kast declared-effects check` reports where the compiler read the ruled callable, here the compiled library, and
     * what a `--declared-effects` query does with the rule.
     */
    private suspend fun assertLibraryBinding(
        fixture: NativeScopedTraceFixture,
        expected: DeclaredEffectsCheckRuleBindingDocument =
            DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.LIBRARY),
    ) {
        assertEquals(expected, checkedRules(fixture).single().second)
    }

    private suspend fun assertLibraryRuleCloses(fixture: NativeScopedTraceFixture) {
        val _ = assertCallbackGraphUnproven(fixture, request())
        assertLibraryBinding(fixture)
        val result = complete(fixture)
        assertEquals(
            listOf(
                RelationCallerAttributionDocument.CallbackInPlace(
                    CallbackInPlaceProofDocument.DeclaredEffect(result.appliedRule()),
                    CallbackEvidenceClassDocument.DECLARED_RULE,
                )
            ),
            result.rows().map { it.second },
        )
        val rule = result.question.proofModel.declaredEffectSets.values.single().rules.values.single()
        assertEquals("effects.string", rule.id.value)
        assertEquals("effects.exactlyOnce(kotlin/String,()->kotlin/Unit)", rule.declaration.value)
        val origin = rule.origin as QueryAppliedCallbackEffectOriginDocument.Library
        assertTrue(origin.artifact.value, origin.artifact.value.contains("effects.jar!/effects/"))
    }

    private fun QueryRunResult.rows(): List<Pair<CompilerSignatureDocument, RelationCallerAttributionDocument>> =
        items.values.map { item ->
            val row = item as QueryResultItemDocument.ExactSymbol
            checkNotNull(row.signature) to row.connections.values.single().attribution
        }

    private fun QueryRunResult.appliedRule(): QueryCallbackEffectRuleReferenceDocument {
        val flow =
            relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
                as QueryCallbackFlowDocument.Observed
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        return (binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet).rule
    }

    /** The R1 control that calls the contract-free `exactlyOnce(String, () -> Unit)` overload in the archive. */
    private fun prepareOverload(libraries: EffectSetLibraries): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to DeclaredEffectArchive.resource("Targets.kt").toString(Charsets.UTF_8),
                "Caller.kt" to DeclaredEffectArchive.resource("r1-control-string-overload.kt").toString(Charsets.UTF_8),
            ),
            "effects-string-overload.json",
            libraries,
        )
}
