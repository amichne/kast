@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ReadAction
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile

class NativeArrayCallbackTest : NativeDependencyCallbackFixture() {
    override val fixtureSdkName = "array-callback-case-jdk"

    override fun runInDispatchThread() = false

    fun testPrimitiveArrayIterationUsesTheReviewedAction() {
        val jar = pinnedLibrary()
        val fixture =
            fixture(
                expression = "seed(1)",
                sources = false,
                helper =
                    "fun post(i: Int) = proof.target()\nfun seed(vararg counts: Int) = counts.forEach { post(it) }\n",
                libraryJar = jar,
            )
        ReadAction.run<RuntimeException> {
            val file = psiManager.findFile(fixture.callerFile) as KtFile
            val call =
                PsiTreeUtil.collectElementsOfType(file, KtCallExpression::class.java).single {
                    it.calleeExpression?.text == "forEach"
                }
            IntellijReadObservation.None.observedAnalyze(call) {
                val resolved = checkNotNull(call.resolveCall())
                val target = resolved.signature.symbol as KaNamedFunctionSymbol
                assertEquals("kotlin.collections.forEach", target.callableId?.asSingleFqName()?.asString())
                val receiver = target.receiverParameter?.returnType as KaClassType
                assertEquals("kotlin.IntArray", receiver.classId.asSingleFqName().asString())
                assertEquals("action", resolved.valueArgumentMapping.values.single().symbol.name.asString())
                assertTrue(target.contractEffects.isEmpty())
                val external = checkNotNull(target.psi?.containingFile?.virtualFile)
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(external.contentsToByteArray())
                val hex = java.util.HexFormat.of().formatHex(digest)
                assertEquals("ArraysKt.class", external.name)
                assertEquals("872436d952bd6216482465e7213427dde8afe9f7d57cdfd3093bb1fcaf3341eb", hex)
            }
            val flow = read(fixture, ownerName = "seed")
            assertEquals(emptySet<CallbackInvocationFlowCause>(), flow.obligations)
            assertEquals(CallbackInvocationScan.EXHAUSTIVE, flow.scan)
            val binding = (flow.binding as CallbackBindingEvidence.DependencyContract).binding
            assertEquals("REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH", binding.binary.provenance.name)
            assertEquals("ZERO_OR_MORE", binding.invocationKind.name)
            assertEquals(0, binding.position.value)
            assertTrue(flow.invocations.isEmpty())
        }
    }

    fun testListIterationUsesTheSelectedIterableAction() {
        val fixture =
            fixture(
                expression = "Unit",
                sources = false,
                helper =
                    "class Bin(val counted: Int)\nclass Ledger { fun post(i: Int) = proof.target() }\n" +
                        "fun Ledger.recordCycleCount(bins: List<Bin>) = bins.forEach { post(it.counted) }\n",
                libraryJar = pinnedLibrary(),
            )
        ReadAction.run<RuntimeException> {
            val file = psiManager.findFile(fixture.callerFile) as KtFile
            val call =
                PsiTreeUtil.collectElementsOfType(file, KtCallExpression::class.java).single {
                    it.calleeExpression?.text == "forEach"
                }
            IntellijReadObservation.None.observedAnalyze(call) {
                val resolved = checkNotNull(call.resolveCall())
                val target = resolved.signature.symbol as KaNamedFunctionSymbol
                val identity = checkNotNull(target.callableId).asSingleFqName().asString()
                val receiver = target.receiverParameter?.returnType as KaClassType
                val external = checkNotNull(target.psi?.containingFile?.virtualFile)
                assertEquals("CollectionsKt.class", external.name)
                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(external.contentsToByteArray())
                assertEquals(
                    "7f74e68459e9c8ae6c69510014b6fe0f565b9389ddbe5acb5e181dd773558878",
                    java.util.HexFormat.of().formatHex(digest),
                )
                assertEquals("kotlin.collections.forEach", identity)
                assertEquals("kotlin.collections.Iterable", receiver.classId.asSingleFqName().asString())
                assertEquals("action", resolved.valueArgumentMapping.values.single().symbol.name.asString())
                assertTrue(target.contractEffects.isEmpty())
            }
            val flow = read(fixture, ownerName = "recordCycleCount")
            assertEquals(emptySet<CallbackInvocationFlowCause>(), flow.obligations)
            val binding = (flow.binding as CallbackBindingEvidence.DependencyContract).binding
            assertEquals("REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH", binding.binary.provenance.name)
            assertEquals("ZERO_OR_MORE", binding.invocationKind.name)
        }
    }

    fun testUnreviewedIterableArchiveKeepsTheInlineParameterProof() =
        assertUnreviewedArchiveProvesOnlyTheInlineParameter("listOf(1).forEach { proof.target() }")

    fun testUserDefinedListIterationStoresTheAction() {
        val fixture =
            fixture(
                expression = "DeferredList().forEach { proof.target() }",
                sources = false,
                helper =
                    "class DeferredList { var later: (() -> Unit)? = null\n" +
                        "fun forEach(action: (Int) -> Unit) { later = { action(1) } } }\n",
                libraryJar = pinnedLibrary(),
            )
        ReadAction.run<RuntimeException> {
            assertFalse(read(fixture).binding is CallbackBindingEvidence.DependencyContract)
        }
    }

    fun testUnreviewedArrayArchiveKeepsTheInlineParameterProof() =
        assertUnreviewedArchiveProvesOnlyTheInlineParameter("intArrayOf(1).forEach { proof.target() }")

    fun testIterableActionOfAnotherVersionKeepsTheInlineParameterProof() =
        assertProvesOnlyTheInlineParameter("listOf(1).forEach { proof.target() }", otherLibrary())

    fun testArrayActionOfAnotherVersionKeepsTheInlineParameterProof() =
        assertProvesOnlyTheInlineParameter("intArrayOf(1).forEach { proof.target() }", otherLibrary())

    fun testArchiveAboveTheReviewedReadLimitKeepsTheInlineParameterProof() = withChangedLibrary { changed ->
        FileSystems.newFileSystem(changed, mapOf("compressionMethod" to "STORED")).use { archive ->
            Files.write(archive.getPath("padding.bin"), ByteArray(ABOVE_REVIEWED_READ_LIMIT))
        }
        assertTrue(Files.size(changed) > ABOVE_REVIEWED_READ_LIMIT)
        assertProvesOnlyTheInlineParameter("listOf(1).forEach { proof.target() }", changed)
    }

    private fun assertUnreviewedArchiveProvesOnlyTheInlineParameter(expression: String) =
        withChangedLibrary { changed ->
            // The time of the first entry differs. The length and every class stay equal, so only the digest can tell.
            val bytes = Files.readAllBytes(changed)
            bytes[FIRST_ENTRY_TIME] = (bytes[FIRST_ENTRY_TIME] + 1).toByte()
            Files.write(changed, bytes)
            assertEquals(Files.size(pinnedLibrary()), Files.size(changed))
            assertProvesOnlyTheInlineParameter(expression, changed)
        }

    private fun assertProvesOnlyTheInlineParameter(expression: String, library: Path) {
        val fixture = fixture(expression, false, libraryJar = library)
        ReadAction.run<RuntimeException> {
            val flow = read(fixture)
            assertEquals(emptySet<CallbackInvocationFlowCause>(), flow.obligations)
            assertEquals(CallbackInvocationScan.EXHAUSTIVE, flow.scan)
            val binding = (flow.binding as CallbackBindingEvidence.DependencyContract).binding
            assertEquals("KOTLIN_INLINE_PARAMETER", binding.binary.provenance.name)
            assertEquals("UNKNOWN", binding.invocationKind.name)
        }
    }

    private fun withChangedLibrary(test: (Path) -> Unit) {
        val changed = Files.createTempFile("array-iteration-changed-", ".jar")
        try {
            // Keep the temporary file's permissions even when the dependency cache is read-only.
            Files.newOutputStream(changed).use { output -> Files.copy(pinnedLibrary(), output) }
            test(changed)
        } finally {
            Files.deleteIfExists(changed)
        }
    }

    fun testDeferredUserDefinedForEachCannotSupplyTheReviewedProof() {
        val fixture =
            fixture(
                expression = "counts.forEach { proof.target() }",
                sources = false,
                helper =
                    "val counts = intArrayOf(1)\nvar later: (() -> Unit)? = null\n" +
                        "fun IntArray.forEach(action: (Int) -> Unit) { later = { action(1) } }\n",
                libraryJar = pinnedLibrary(),
            )
        ReadAction.run<RuntimeException> {
            val flow = read(fixture)
            assertFalse(flow.binding is CallbackBindingEvidence.DependencyContract)
        }
    }

    private fun pinnedLibrary(): Path = library("2.4.10")

    private fun otherLibrary(): Path = library("2.4.21")

    private fun library(version: String): Path =
        Path.of(checkNotNull(javaClass.getResource("/reviewed-libraries/kotlin-stdlib-$version.jar")).toURI())

    private companion object {
        const val FIRST_ENTRY_TIME = 10
        const val ABOVE_REVIEWED_READ_LIMIT = 8_388_609
    }
}
