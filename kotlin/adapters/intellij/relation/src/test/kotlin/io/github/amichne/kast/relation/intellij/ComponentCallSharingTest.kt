package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import java.nio.file.Path
import java.util.concurrent.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** One read overlaps another one when it runs while the other one reads a file. */
class ComponentCallSharingTest {
    private val subject = RelationReadTest().request(RelationMeaning.References).subject
    private val files = listOf("A.kt", "B.kt", "C.kt").map(::file)
    private val parsed = mutableListOf<String>()

    @Test
    fun `reads that overlap divide the files`() {
        val calls = calls()
        val outer = calls.read { first -> if (first == files[0]) assertEquals(files, calls.read()) }
        assertEquals(files, outer)
        // The inner read has no other file left when it comes back to A, so it does not wait for the outer read.
        assertEquals(listOf("A.kt", "B.kt", "C.kt", "A.kt"), parsed)
    }

    @Test
    fun `a later read parses no file`() {
        val calls = calls()
        assertEquals(files, calls.read())
        assertEquals(files, calls.read())
        assertEquals(listOf("A.kt", "B.kt", "C.kt"), parsed)
    }

    @Test
    fun `a cancelled read leaves its file to the next read`() {
        val calls = calls()
        val _ =
            assertThrows(CancellationException::class.java) {
                val _ = calls.read { if (it == files[1]) throw CancellationException("cancelled") }
            }
        assertEquals(files, calls.read())
        assertEquals(listOf("A.kt", "B.kt", "B.kt", "C.kt"), parsed)
    }

    /** No calls fit. The inner read learns that from B, and then it reads no other file ahead. */
    @Test
    fun `without room a read parses at most one file ahead`() {
        val limits =
            ReadLimits.resolve(mapOf(ReadLimitParameter.QUERY_CHECKPOINT_BYTES.environmentKey to "1")).refined()
        val calls = calls(limits)
        val outer = calls.read { first -> if (first == files[0]) assertEquals(files, calls.read()) }
        assertEquals(files, outer)
        assertEquals(listOf("A.kt", "B.kt", "A.kt", "B.kt", "C.kt", "B.kt", "C.kt"), parsed)
    }

    @Test
    fun `a stopped read visits no later file`() {
        val visited = mutableListOf<SymbolDiscoveryFileIdentity>()
        val completed =
            calls().visit(files, { FileComponentCalls.Found(emptyList()) }) { file, _ ->
                visited += file
                file != files[1]
            }
        assertEquals(false to files.take(2), completed to visited)
    }

    private fun calls(limits: ReadLimits = ReadLimits.Default): ComponentCallReuse =
        RetainedComponentCalls().under(subject.lease, limits)

    /** The files that one read visits. [during] runs while the read has the file. */
    private fun ComponentCallReuse.read(
        during: (SymbolDiscoveryFileIdentity) -> Unit = {}
    ): List<SymbolDiscoveryFileIdentity> {
        val visited = mutableListOf<SymbolDiscoveryFileIdentity>()
        val completed =
            visit(
                files = files,
                read = { file ->
                    parsed += file.stableValue.substringAfterLast('/')
                    during(file)
                    FOUND
                },
            ) { file, found ->
                assertEquals(FOUND, found)
                visited.add(file)
            }
        assertEquals(true, completed)
        return visited
    }

    private fun file(name: String): SymbolDiscoveryFileIdentity {
        val root = subject.lease.workspaceRoot
        return SymbolDiscoveryFileIdentity.fromBoundary(root, Path.of(root.value, name), "file:///$name").refined()
    }

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> throw AssertionError("Unexpected rejection: $failure")
        }

    private companion object {
        val FOUND =
            FileComponentCalls.Found(
                listOf(ComponentCall(position = 0, entry = TextRange(0, 1), target = ComponentCallTarget.Open))
            )
    }
}
