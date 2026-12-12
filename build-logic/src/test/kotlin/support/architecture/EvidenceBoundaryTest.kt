package support.architecture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path

class EvidenceBoundaryTest {
    private val missing = EvidenceDeclarations.inspect(emptyList()).issues

    @Test
    fun `missing anchors fail closed and private typed operations add no findings`(@TempDir root: Path) {
        assertTrue("Missing evidence value class kernel/EvidenceGeneration" in missing)
        val admitted = inspect(root, Closed::class.java, Closed.Companion::class.java)
        assertEquals(missing, admitted)
    }

    @Test
    fun `independent inline expansions have separate JVM owners but the same local Kotlin name`(@TempDir root: Path) {
        val first = listOf("a").groupingBy { it.length }.javaClass
        val second = listOf("b").groupingBy { it.length }.javaClass
        assertTrue(first != second)
        assertEquals(
            first.getAnnotation(Metadata::class.java).data2.first(),
            second.getAnnotation(Metadata::class.java).data2.first(),
        )
        assertEquals(missing, inspect(root, first, second))
    }

    @Test
    fun `the same JVM class twice is still invalid input`(@TempDir root: Path) {
        val resource = "/${MarkerValue::class.java.name.replace('.', '/')}.class"
        val bytes = requireNotNull(javaClass.getResourceAsStream(resource)).use { it.readBytes() }
        val first = Files.write(root.resolve("a.class"), bytes)
        val second = Files.write(root.resolve("b.class"), bytes)
        val issues = EvidenceDeclarations.inspect(listOf(first, second)).issues
        assertTrue("Invalid evidence metadata in $second" in issues)
    }

    @Test
    fun `inferred and nested types including companion factories are inspected`(@TempDir root: Path) {
        val issues = inspect(root, Exposed::class.java, Exposed.Companion::class.java) - missing.toSet()
        val owner = "support/architecture/EvidenceBoundaryTest.Exposed"
        assertEquals(
            setOf(
                "Open construction $owner",
                "Open storage $owner.number",
                "Scalar $owner.number kotlin/Long",
                "Scalar $owner.extract return kotlin/Long",
                "Nullable $owner.related return[0]",
                "Scalar $owner.related return[0] kotlin/Long",
                "Scalar $owner.Companion.make input kotlin/Long",
                "Nullable $owner.Companion.make return",
            ),
            issues.toSet(),
        )
    }

    @Test
    fun `a missing companion or corrupted metadata cannot erase the check`(@TempDir root: Path) {
        val issues = inspect(root, Closed::class.java) - missing.toSet()
        assertEquals(listOf("Missing companion metadata support/architecture/EvidenceBoundaryTest.Closed"), issues)
        val file = Files.write(root.resolve("bad.class"), byteArrayOf(0))
        val errors = EvidenceDeclarations.inspect(listOf(file)).issues - missing.toSet()
        assertEquals(listOf("Malformed evidence class $file"), errors)
    }

    @Test
    fun `file facades and non-value consumers cannot convert a protected value to a scalar`(@TempDir root: Path) {
        val facade = Class.forName("support.architecture.EvidenceBoundaryTestKt", false, javaClass.classLoader)
        val issues = inspect(root, MarkerValue::class.java, MarkerMapper::class.java, facade) - missing.toSet()
        assertEquals(
            setOf(
                "Scalar support/architecture/EvidenceBoundaryTestKt.asCount return kotlin/Long",
                "Scalar support/architecture/MarkerMapper.convert return kotlin/Long",
                "Scalar support/architecture/MarkerMapper.decode raw kotlin/Long",
            ),
            issues.toSet(),
        )
    }

    @Test
    fun `the evidence owner also needs a reviewed binding to its raw operations`() {
        val target = JvmMember.of("sample/Value", "raw", "()J")
        val invoked = JvmMember.of("sample/Helpers", "asCount", "()J")
        val actual = EvidenceCodecs(setOf(target))
        val row = EvidenceCodecs.identity(ModuleId.EVIDENCE_READ, invoked, target)
        actual.record(ModuleId.EVIDENCE_READ, invoked, target)
        assertTrue("Unauthorized evidence codec use $row" in actual.issues(listOf(EvidenceCodecs.header)))
        assertEquals(emptyList<String>(), actual.issues(listOf(EvidenceCodecs.header, row)))
    }

    @Test
    fun `receipt primitives are mandatory even if the rest of the value surface is valid`() {
        for (name in listOf("BodyExactReference", "ChangeReceiptIdentity", "HistoricalApprovalChallenge", "HistoricalRecoveryRecordDigest")) {
            assertTrue("Missing evidence value class change/verify/$name" in missing, name)
        }
    }

    @Test
    fun `receipt bindings and representation operations are independently visible`(@TempDir root: Path) {
        val names = listOf("ReceiptCodec", "ReceiptRepresentation")
        val bytes = ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "sample/Receipts", null, "java/lang/Object", null)
            for (annotation in names) {
                visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, annotation, "()V", null, null).apply {
                    visitAnnotation("Lio/github/amichne/kast/change/verify/$annotation;", false).visitEnd()
                    visitCode()
                    visitInsn(Opcodes.RETURN)
                    visitMaxs(0, 0)
                    visitEnd()
                }
            }
            visitEnd()
        }.toByteArray()
        val actual = EvidenceDeclarations.inspect(listOf(Files.write(root.resolve("Receipts.class"), bytes)))
        assertEquals(names.map { JvmMember.of("sample/Receipts", it, "()V") }.toSet(), actual.codecs)
    }

    @Test
    fun `direct and handle access to a binary marked codec require their exact bindings`(@TempDir root: Path) {
        val codec = JvmMember.of("sample/Codec", "decode", "(J)V")
        val bytes = ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "sample/Codec", null, "java/lang/Object", null)
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "decode", "(J)V", null, null).apply {
                visitAnnotation("Lio/github/amichne/kast/evidence/read/EvidenceCodec;", false).visitEnd()
                visitCode()
                visitInsn(Opcodes.RETURN)
                visitMaxs(0, 2)
                visitEnd()
            }
            visitEnd()
        }.toByteArray()
        val marked = EvidenceDeclarations.inspect(listOf(Files.write(root.resolve("Codec.class"), bytes)))
        assertEquals(setOf(codec), marked.codecs)
        val actual = EvidenceCodecs(marked.codecs)
        val policy = (KastArchitecturePolicy.validate() as ArchitecturePolicyValidation.Valid).architecture
        val owner = ModuleId.KERNEL
        val module = policy.modules.getValue(owner)
        val caller = HostedReadClassBytes.capture("Consumer.class", consumer())
        assertInstanceOf<BytecodeScanOutcome.Scanned>(JvmEffectScanner.scanBytes(module, listOf(caller), actual))

        fun binding(method: String, descriptor: String = "()V") =
            EvidenceCodecs.identity(owner, JvmMember.of("sample/Consumer", method, descriptor), codec)

        val direct = binding("direct")
        val handle = binding("handle")
        val rows = listOf(EvidenceCodecs.header, direct, handle)
        assertEquals(emptyList<String>(), actual.issues(rows))
        assertEquals(listOf("Unauthorized evidence codec use $handle"), actual.issues(rows.dropLast(1)))
        val other = binding("direct", "(I)V")
        assertEquals(
            listOf("Unused evidence codec binding $other", "Unauthorized evidence codec use $direct"),
            actual.issues(listOf(EvidenceCodecs.header, other, handle)),
        )
        assertEquals(listOf("Evidence codec bindings must be sorted and unique"), actual.issues(rows + handle))
    }

    private fun inspect(root: Path, vararg types: Class<*>): List<String> {
        val files = types.map { type ->
            val resource = "/${type.name.replace('.', '/')}.class"
            val file = root.resolve("${type.name}.class")
            requireNotNull(type.getResourceAsStream(resource)).use { Files.copy(it, file) }
            file
        }
        return EvidenceDeclarations.inspect(files).issues
    }

    private fun consumer(): ByteArray = ClassWriter(0).apply {
        visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "sample/Consumer", null, "java/lang/Object", null)
        visitMethod(Opcodes.ACC_STATIC, "direct", "()V", null, null).apply {
            visitCode()
            visitInsn(Opcodes.LCONST_0)
            visitMethodInsn(Opcodes.INVOKESTATIC, "sample/Codec", "decode", "(J)V", false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(2, 0)
            visitEnd()
        }
        visitMethod(Opcodes.ACC_STATIC, "handle", "()V", null, null).apply {
            visitCode()
            visitLdcInsn(Handle(Opcodes.H_INVOKESTATIC, "sample/Codec", "decode", "(J)V", false))
            visitInsn(Opcodes.POP)
            visitInsn(Opcodes.RETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        visitEnd()
    }.toByteArray()

    @JvmInline
    private value class Closed private constructor(private val number: Long) : Comparable<Closed> {
        override fun compareTo(other: Closed) = number.compareTo(other.number)

        companion object {
            fun combine(left: Closed, right: Closed) = maxOf(left, right)
        }
    }

    @JvmInline
    private value class Exposed(val number: Long) {
        fun extract() = number
        fun related(): List<Long?> = listOf(number, null)

        companion object {
            fun make(input: Long) = if (input > 0) Exposed(input) else null
        }
    }
}

@JvmInline
value class MarkerValue private constructor(private val raw: Long) {
    internal fun encoded() = raw
}

fun MarkerValue.asCount() = encoded()

class MarkerMapper {
    fun convert(input: MarkerValue) = input.encoded()
    fun decode(raw: Long): MarkerValue = error(raw)
}
