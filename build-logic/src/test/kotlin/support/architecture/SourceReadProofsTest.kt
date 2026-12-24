package support.architecture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path

class SourceReadProofsTest {
    private val proof = "L${SourceReadProofs.PROOF};"
    private val compiler = operation("sample/CompilerPort", "read", "(Lsample/Request;$proof)Lsample/Compilation;")
    private val service = operation("sample/Operations", "read", "(Lsample/Request;)Lsample/Result;")
    private val exact = operation("sample/ExactPort", "describe", "(Lsample/Selector;)Lsample/Symbol;")
    private val complete = constructor("sample/Result\$Complete", "(Lsample/Page;$proof)V")
    private val rows =
        listOf(
            row(compiler, SourceReadEvidence.PROOF_PARAMETER),
            row(exact, SourceReadEvidence.NAMED_SOURCE),
            row(service, SourceReadEvidence.PROOF_IN_RESULT, "sample/Result\$Complete"),
        )

    @Test
    fun `a reviewed list that names each operation and the one coverage check is accepted`() {
        assertEquals(emptyList<String>(), issues(rows))
    }

    @Test
    fun `an operation with no row fails the build`() {
        val added = operation("sample/NewPort", "enumerate", "(Lsample/Scope;)Ljava/util/List;")

        assertEquals(
            listOf("Read operation without evidence sample/NewPort\tenumerate\t(Lsample/Scope;)Ljava/util/List;"),
            issues(rows, operations = setOf(compiler, service, exact, added)),
        )
    }

    @Test
    fun `a row for an operation that no longer exists fails the build`() {
        assertEquals(
            listOf("Unused source read row sample/ExactPort\tdescribe\t(Lsample/Selector;)Lsample/Symbol;"),
            issues(rows, operations = setOf(compiler, service)),
        )
    }

    @Test
    fun `a row cannot claim a proof parameter that the operation does not take`() {
        val claimed = rows.map { if (it.startsWith("sample/ExactPort")) row(exact, SourceReadEvidence.PROOF_PARAMETER) else it }

        assertEquals(listOf("Proof parameter mismatch ${exact.member.identity()}"), issues(claimed))
    }

    @Test
    fun `an operation that takes the proof cannot be listed as any other kind`() {
        val hidden = rows.map { if (it.startsWith("sample/CompilerPort")) row(compiler, SourceReadEvidence.NO_SOURCE) else it }

        assertEquals(listOf("Proof parameter mismatch ${compiler.member.identity()}"), issues(hidden))
    }

    @Test
    fun `a complete result with a constructor that takes no proof fails the build`() {
        val open = constructor("sample/Result\$Complete", "(Lsample/Page;)V")

        assertEquals(
            listOf("Constructor of sample/Result\$Complete takes no proof (Lsample/Page;)V"),
            issues(rows, constructors = listOf(complete, open)),
        )
    }

    @Test
    fun `a result holder must be a class that the operation returns`() {
        val other = constructor("sample/Other\$Complete", "($proof)V")
        val moved = rows.dropLast(1) + row(service, SourceReadEvidence.PROOF_IN_RESULT, "sample/Other\$Complete")

        assertEquals(
            listOf("Proof holder sample/Other\$Complete is not returned by ${service.member.identity()}"),
            issues(moved, constructors = listOf(complete, other)),
        )
    }

    @Test
    fun `a covering operation must itself carry the proof`() {
        val covered = rows.take(1) + row(exact, SourceReadEvidence.COVERED_BY, "sample/ExactPort") + rows.drop(2)

        assertEquals(
            listOf("Covering operation sample/ExactPort of ${exact.member.identity()} carries no proof"),
            issues(covered),
        )
    }

    @Test
    fun `any other code that creates the proof fails the build`() {
        val proofs = proofs()
        proofs.record(ModuleId.RELATION_SERVICE, JvmMember.of("sample/Service", "read", "()V"), mint)

        assertEquals(
            listOf("Unauthorized proof of imported source roots in :relation:service\tsample/Service"),
            proofs.issues(listOf(SourceReadProofs.HEADER) + rows),
        )
    }

    @Test
    fun `a list with operations and no coverage check fails the build`() {
        val proofs = SourceReadProofs(setOf(compiler, service, exact), mapOf(complete.member.owner to listOf(complete)))

        assertEquals(listOf("No coverage check creates the proof"), proofs.issues(listOf(SourceReadProofs.HEADER) + rows))
    }

    @Test
    fun `each method of an open interface is an operation and a sealed result is not`(@TempDir root: Path) {
        write(root, "sample/Port", Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT) {
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "read", "()Lsample/Result;", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC, "place", "()V", null, null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "helper", "()V", null, null).visitEnd()
        }
        write(root, "sample/Result", Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT) {
            visitPermittedSubclass("sample/Result\$Complete")
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT, "getPage", "()V", null, null).visitEnd()
        }
        write(root, "sample/Result\$Complete", Opcodes.ACC_PUBLIC) {
            visitMethod(Opcodes.ACC_PRIVATE, "<init>", "(Ljava/util/List;)V", "(Ljava/util/List<$proof>;)V", null).visitEnd()
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_SYNTHETIC, "<init>", "(Ljava/util/List;Lsample/Marker;)V", null, null)
                .visitEnd()
        }
        val inspection = SourceReadProofs.inspect(Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).toList() })
        val listed =
            listOf(
                "sample/Port\tplace\t()V\tNO_SOURCE\t-",
                "sample/Port\tread\t()Lsample/Result;\tPROOF_IN_RESULT\tsample/Result\$Complete",
            )

        assertEquals(emptyList<String>(), inspection.issues)
        inspection.proofs.record(ModuleId.SYMBOL_INTELLIJ, coverageCheck, mint)
        assertEquals(emptyList<String>(), inspection.proofs.issues(listOf(SourceReadProofs.HEADER) + listed))
    }

    private val mint = JvmMember.of("${SourceReadProofs.PROOF}\$Companion", "observed", "()$proof")
    private val coverageCheck =
        JvmMember.of("io/github/amichne/kast/symbol/intellij/ProjectBoundSourceRootCoverageKt", "imported", "()V")

    private fun proofs(
        operations: Set<SourceReadMember> = setOf(compiler, service, exact),
        constructors: List<SourceReadMember> = listOf(complete),
    ) =
        SourceReadProofs(operations, constructors.groupBy { it.member.owner }).also {
            it.record(ModuleId.SYMBOL_INTELLIJ, coverageCheck, mint)
        }

    private fun issues(
        rows: List<String>,
        operations: Set<SourceReadMember> = setOf(compiler, service, exact),
        constructors: List<SourceReadMember> = listOf(complete),
    ) = proofs(operations, constructors).issues(listOf(SourceReadProofs.HEADER) + rows)

    private fun operation(owner: String, name: String, descriptor: String) =
        SourceReadMember(JvmMember.of(owner, name, descriptor), "")

    private fun constructor(owner: String, descriptor: String) = operation(owner, "<init>", descriptor)

    private fun row(operation: SourceReadMember, evidence: SourceReadEvidence, holders: String = SourceReadProofs.NO_HOLDER) =
        "${operation.member.identity()}\t${evidence.name}\t$holders"

    private fun JvmMember.identity() = "${owner.internalName}\t${name.value}\t${descriptor.value}"

    private fun write(root: Path, name: String, access: Int, body: ClassWriter.() -> Unit) {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, access, name, null, "java/lang/Object", null)
        writer.body()
        writer.visitEnd()
        val file = root.resolve("$name.class")
        Files.createDirectories(file.parent)
        Files.write(file, writer.toByteArray())
    }
}
