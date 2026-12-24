package support.architecture

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Files
import java.nio.file.Path

sealed interface BytecodeScanFailure {
    data class UnreadableClass(val path: Path) : BytecodeScanFailure

    data class InvalidClassIdentity(val relativeName: String) : BytecodeScanFailure

    data class MalformedClass(val path: Path) : BytecodeScanFailure

    /** Compiler enclosure links among these classes form a cycle, so no source member declares them. */
    data class CyclicSourceAttribution(val owners: Set<JvmClassName>) : BytecodeScanFailure
}

internal class HostedReadClassBytes private constructor(
    val relativeName: String,
    bytes: ByteArray,
) {
    private val snapshot: ByteArray = bytes.copyOf()

    internal fun <T> useBytes(block: (ByteArray) -> T): T = block(snapshot.copyOf())

    internal companion object {
        /**
         * Proof transition: `(String, ByteArray) -> HostedReadClassBytes`.
         *
         * Captures an owner-confined immutable byte snapshot. The caller's mutable array is never
         * retained, and byte extraction returns only a copy at the scanner or digest boundary.
         */
        fun capture(relativeName: String, bytes: ByteArray): HostedReadClassBytes =
            HostedReadClassBytes(relativeName, bytes)
    }
}

sealed interface BytecodeScanOutcome {
    sealed interface Scanned : BytecodeScanOutcome {
        fun effects(): Set<EffectObservation>
    }

    sealed interface Failed : BytecodeScanOutcome {
        fun failures(): List<BytecodeScanFailure>
    }
}

private class ScannedBytecodeOutcome(effects: Set<EffectObservation>) : BytecodeScanOutcome.Scanned {
    private val snapshot = effects.toSet()

    override fun effects(): Set<EffectObservation> = snapshot.toMutableSet()
}

private class FailedBytecodeScanOutcome(failures: List<BytecodeScanFailure>) :
    BytecodeScanOutcome.Failed {
    private val snapshot = failures.toList()

    override fun failures(): List<BytecodeScanFailure> = snapshot.toMutableList()
}

object JvmEffectScanner {
    /**
     * Proof transition: `(ValidatedModulePolicy, Iterable<Path>) -> BytecodeScanOutcome`.
     *
     * Establishes an exact set of JVM references governed by the validated module's role effect
     * profile. [BytecodeScanOutcome.Failed] is the closed expected failure for unreadable or
     * malformed bytecode. Raw paths and ASM values are extracted only inside this scanner.
     */
    fun scan(
        module: ValidatedModulePolicy,
        classFiles: Iterable<Path>,
    ): BytecodeScanOutcome = scan(module, classFiles, EvidenceCodecs(emptySet()))

    internal fun scan(
        module: ValidatedModulePolicy,
        classFiles: Iterable<Path>,
        evidence: EvidenceCodecs,
        proofs: SourceReadProofs = SourceReadProofs.none(),
    ): BytecodeScanOutcome {
        val failures = mutableListOf<BytecodeScanFailure>()
        val classes = classFiles.sortedBy(Path::toString).mapNotNull { classFile ->
            try {
                HostedReadClassBytes.capture(classFile.toString(), Files.readAllBytes(classFile))
            } catch (_: IOException) {
                failures += BytecodeScanFailure.UnreadableClass(classFile)
                null
            } catch (_: SecurityException) {
                failures += BytecodeScanFailure.UnreadableClass(classFile)
                null
            }
        }
        if (failures.isNotEmpty()) return FailedBytecodeScanOutcome(failures)
        return scanBytes(module, classes, evidence, proofs)
    }

    /**
     * Proof transition: `(ValidatedModulePolicy, Iterable<HostedReadClassBytes>) ->
     * BytecodeScanOutcome`.
     *
     * Establishes the finite JVM effects of the exact admitted bytes supplied by the caller, so
     * inventory hashing and scanning can share one immutable observation. Each effect names the
     * source member that declares its compiled caller, read from these same classes. Malformed
     * bytes remain closed [BytecodeScanFailure.MalformedClass] data, and cyclic compiler
     * enclosure remains [BytecodeScanFailure.CyclicSourceAttribution]. Raw ASM extraction is
     * confined here.
     */
    internal fun scanBytes(
        module: ValidatedModulePolicy,
        classes: Iterable<HostedReadClassBytes>,
        evidence: EvidenceCodecs = EvidenceCodecs(emptySet()),
        proofs: SourceReadProofs = SourceReadProofs.none(),
    ): BytecodeScanOutcome {
        val sorted = classes.sortedBy(HostedReadClassBytes::relativeName)
        val attribution = when (val attributed = attribute(sorted)) {
            is SourceAttributionRead.Read -> attributed.attribution
            is SourceAttributionRead.Failed -> return FailedBytecodeScanOutcome(attributed.failures)
        }
        val effects = linkedSetOf<EffectObservation>()
        val failures = mutableListOf<BytecodeScanFailure>()
        sorted.forEach { artifact ->
            val identity = try {
                Path.of(artifact.relativeName)
            } catch (_: InvalidPathException) {
                failures += BytecodeScanFailure.InvalidClassIdentity(artifact.relativeName)
                return@forEach
            }
            try {
                artifact.useBytes { bytes ->
                    ClassReader(bytes).accept(
                        EffectClassVisitor(module, attribution, effects, evidence, proofs),
                        ClassReader.SKIP_FRAMES,
                    )
                }
            } catch (_: IllegalArgumentException) {
                failures += BytecodeScanFailure.MalformedClass(identity)
            } catch (_: IndexOutOfBoundsException) {
                failures += BytecodeScanFailure.MalformedClass(identity)
            }
        }
        return if (failures.isEmpty()) {
            ScannedBytecodeOutcome(effects)
        } else {
            FailedBytecodeScanOutcome(failures)
        }
    }

    private sealed interface SourceAttributionRead {
        data class Read(val attribution: JvmSourceAttribution) : SourceAttributionRead

        data class Failed(val failures: List<BytecodeScanFailure>) : SourceAttributionRead
    }

    private fun attribute(classes: List<HostedReadClassBytes>): SourceAttributionRead {
        val failures = mutableListOf<BytecodeScanFailure>()
        val enclosures = classes.mapNotNull { artifact ->
            val identity = try {
                Path.of(artifact.relativeName)
            } catch (_: InvalidPathException) {
                failures += BytecodeScanFailure.InvalidClassIdentity(artifact.relativeName)
                return@mapNotNull null
            }
            try {
                artifact.useBytes { bytes ->
                    JvmClassEnclosureVisitor().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }
                        .enclosure()
                }
            } catch (_: IllegalArgumentException) {
                failures += BytecodeScanFailure.MalformedClass(identity)
                null
            } catch (_: IndexOutOfBoundsException) {
                failures += BytecodeScanFailure.MalformedClass(identity)
                null
            }
        }
        if (failures.isNotEmpty()) return SourceAttributionRead.Failed(failures)
        return when (val outcome = JvmSourceAttribution.establish(enclosures)) {
            is JvmSourceAttributionOutcome.Established -> SourceAttributionRead.Read(outcome.attribution)
            is JvmSourceAttributionOutcome.Cyclic -> SourceAttributionRead.Failed(
                listOf(BytecodeScanFailure.CyclicSourceAttribution(outcome.owners)),
            )
        }
    }
}

internal object JvmEffectClassifier {
    /**
     * Proof transition: `(ValidatedModulePolicy, JvmMember, JvmMember) -> Set<ForbiddenEffect>`.
     * Establishes the complete finite effect classification for one compiled JVM reference. The
     * mapping is total and has no expected failure; raw ASM values remain outside this boundary.
     */
    fun classify(
        module: ValidatedModulePolicy,
        caller: JvmMember,
        target: JvmMember,
    ): Set<ForbiddenEffect> = EffectRules.classify(module.role, caller, target)
}

private class EffectClassVisitor(
    private val module: ValidatedModulePolicy,
    private val attribution: JvmSourceAttribution,
    private val effects: MutableSet<EffectObservation>,
    private val evidence: EvidenceCodecs,
    private val proofs: SourceReadProofs,
) : ClassVisitor(Opcodes.ASM9) {
    private lateinit var classInternalName: String

    override fun visit(
        version: Int,
        access: Int,
        name: String,
        signature: String?,
        superName: String?,
        interfaces: Array<out String>?,
    ) {
        classInternalName = name
        val caller = JvmMember(JvmClassName(classInternalName), JvmMemberName("<class>"), JvmDescriptor(""))
        superName?.let { record(caller, typeMember(it)) }
        interfaces.orEmpty().forEach { record(caller, typeMember(it)) }
    }

    override fun visitField(
        access: Int,
        name: String,
        descriptor: String,
        signature: String?,
        value: Any?,
    ): FieldVisitor? {
        val caller = JvmMember(JvmClassName(classInternalName), JvmMemberName(name), JvmDescriptor(descriptor))
        recordDescriptorTypes(caller, descriptor)
        recordConstant(caller, value)
        return null
    }

    override fun visitMethod(
        access: Int,
        name: String,
        descriptor: String,
        signature: String?,
        exceptions: Array<out String>?,
    ): MethodVisitor {
        val caller = JvmMember(JvmClassName(classInternalName), JvmMemberName(name), JvmDescriptor(descriptor))
        recordDescriptorTypes(caller, descriptor)
        exceptions.orEmpty().forEach { record(caller, typeMember(it)) }
        return object : MethodVisitor(Opcodes.ASM9) {
            // The string constant whose value reaches the next call as its first argument, if any.
            private var operand: String? = null

            // Consecutive `Path.getParent()` calls whose results feed each other directly.
            private var parents = 0

            override fun visitMethodInsn(
                opcode: Int,
                owner: String,
                name: String,
                descriptor: String,
                isInterface: Boolean,
            ) {
                val target = JvmMember.of(owner, name, descriptor)
                record(caller, target)
                if (InstallationPathDerivationRule.derives(target, operand)) {
                    observe(ForbiddenEffect.INSTALLATION_PATH_DERIVATION, caller, target)
                }
                operand = null
                parents = InstallationParentDerivationRule.next(parents, target)
                if (InstallationParentDerivationRule.climbs(parents, target)) {
                    observe(ForbiddenEffect.INSTALLATION_PARENT_DERIVATION, caller, target)
                }
            }

            override fun visitFieldInsn(
                opcode: Int,
                owner: String,
                name: String,
                descriptor: String,
            ) {
                record(caller, JvmMember.of(owner, name, descriptor))
                operand = null
                parents = 0
            }

            override fun visitTypeInsn(
                opcode: Int,
                type: String,
            ) {
                record(caller, typeMember(type))
                // Kotlin passes an empty vararg array after the first `Path.of` argument.
                if (opcode != Opcodes.ANEWARRAY || type != "java/lang/String") operand = null
                parents = 0
            }

            override fun visitLdcInsn(value: Any?) {
                recordConstant(caller, value)
                operand = value as? String
                // A constant here can only feed the null check that Kotlin inserts between two chained calls.
            }

            override fun visitInsn(opcode: Int) {
                if (opcode != Opcodes.ICONST_0) operand = null
                if (opcode != Opcodes.DUP) parents = 0
            }

            override fun visitIntInsn(opcode: Int, operand: Int) {
                this.operand = null
                parents = 0
            }

            override fun visitVarInsn(opcode: Int, varIndex: Int) {
                operand = null
                parents = 0
            }

            override fun visitJumpInsn(opcode: Int, label: Label) {
                operand = null
                // A safe call `parent?.parent` branches on the duplicated receiver and keeps the chain.
                if (opcode != Opcodes.IFNULL && opcode != Opcodes.IFNONNULL) parents = 0
            }

            override fun visitIincInsn(varIndex: Int, increment: Int) {
                operand = null
                parents = 0
            }

            override fun visitTableSwitchInsn(minimum: Int, maximum: Int, default: Label, vararg labels: Label) {
                operand = null
                parents = 0
            }

            override fun visitLookupSwitchInsn(default: Label, keys: IntArray, labels: Array<out Label>) {
                operand = null
                parents = 0
            }

            override fun visitMultiANewArrayInsn(descriptor: String, dimensions: Int) {
                operand = null
                parents = 0
            }

            override fun visitInvokeDynamicInsn(
                name: String,
                descriptor: String,
                bootstrapMethodHandle: Handle,
                vararg bootstrapMethodArguments: Any,
            ) {
                recordHandle(caller, bootstrapMethodHandle)
                bootstrapMethodArguments.forEach { recordConstant(caller, it) }
                recordDescriptorTypes(caller, descriptor)
                operand = concatenationPrefix(bootstrapMethodHandle, bootstrapMethodArguments)
                parents = 0
            }
        }
    }

    /** The literal prefix of an indy string-concatenation recipe; `\u0001` and `\u0002` mark dynamic parts. */
    private fun concatenationPrefix(bootstrap: Handle, arguments: Array<out Any>): String? =
        if (
            bootstrap.owner == "java/lang/invoke/StringConcatFactory" &&
            bootstrap.name == "makeConcatWithConstants"
        ) {
            (arguments.firstOrNull() as? String)?.takeWhile { it != '\u0001' && it != '\u0002' }
        } else {
            null
        }

    private fun recordConstant(
        caller: JvmMember,
        value: Any?,
    ) {
        when (value) {
            is Type -> value.referencedInternalNames().forEach { record(caller, typeMember(it)) }
            is Handle -> recordHandle(caller, value)
            is ConstantDynamic -> {
                recordHandle(caller, value.bootstrapMethod)
                repeat(value.bootstrapMethodArgumentCount) { index ->
                    recordConstant(caller, value.getBootstrapMethodArgument(index))
                }
            }
        }
    }

    private fun recordHandle(
        caller: JvmMember,
        handle: Handle,
    ) {
        record(caller, JvmMember.of(handle.owner, handle.name, handle.desc))
    }

    private fun recordDescriptorTypes(
        caller: JvmMember,
        descriptor: String,
    ) {
        Type.getType(descriptor).referencedInternalNames()
            .forEach { record(caller, typeMember(it)) }
    }

    /** Classifies one reference from its compiled caller's declaring source member. */
    private fun record(
        caller: JvmMember,
        target: JvmMember,
    ) {
        val declaration = attribution.declaringMember(caller)
        evidence.record(module.id, declaration, target)
        proofs.record(module.id, declaration, target)
        JvmEffectClassifier.classify(module, declaration, target).forEach { effect ->
            observe(effect, caller, target)
        }
    }

    private fun observe(
        effect: ForbiddenEffect,
        compiledCaller: JvmMember,
        target: JvmMember,
    ) {
        effects += EffectObservation(
            module.id,
            effect,
            attribution.declaringMember(compiledCaller),
            target,
            compiledCaller,
        )
    }

    private fun typeMember(internalName: String): JvmMember =
        JvmMember.of(internalName, "<type>", "")
}

private fun Type.referencedInternalNames(): Set<String> = when (sort) {
    Type.OBJECT -> setOf(internalName)
    Type.ARRAY -> elementType.referencedInternalNames()
    Type.METHOD -> (argumentTypes.asList() + returnType).flatMapTo(linkedSetOf(), Type::referencedInternalNames)
    else -> emptySet()
}
